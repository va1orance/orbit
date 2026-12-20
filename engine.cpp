#include "llama.h"
#include <jni.h>
#include <dlfcn.h>
#include <dirent.h>
#include <fcntl.h>
#include <sched.h>
#include <signal.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <mutex>

using namespace std;

static llama_model *model = nullptr;
static llama_context *ctx = nullptr;
static vector<llama_token> cached;
static string loaded;
static atomic<bool> cancel{false};
static ggml_backend_dev_t device[4] = {nullptr, nullptr, nullptr, nullptr};

static mutex log_mu;
static int log_fd = -1;
static const char * volatile g_stage = "idle";
static struct sigaction prev_sig[5];
static const int crash_sigs[5] = {SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL};

static void write_raw(const char *s) {
    if (log_fd >= 0 && s) {
        (void)write(log_fd, s, strlen(s));
    }
}

static void crash_handler(int sig) {
    write_raw("\n[ORBIT CRASH] signal=");
    char num[16];
    int n = 0, v = sig;
    if (v == 0) num[n++] = '0';
    else {
        char tmp[16]; int t = 0;
        while (v > 0 && t < 15) { tmp[t++] = char('0' + (v % 10)); v /= 10; }
        while (t > 0) num[n++] = tmp[--t];
    }
    num[n] = '\0';
    write_raw(num);
    write_raw(" stage=");
    write_raw(g_stage ? g_stage : "unknown");
    write_raw("\n");
    for (int i = 0; i < 5; i++) {
        if (crash_sigs[i] == sig) {
            sigaction(sig, &prev_sig[i], nullptr);
            break;
        }
    }
    raise(sig);
}

static void log_line(const string &msg) {
    lock_guard<mutex> lk(log_mu);
    if (log_fd < 0) return;
    (void)write(log_fd, msg.data(), msg.size());
    if (msg.empty() || msg.back() != '\n') (void)write(log_fd, "\n", 1);
}

static void abort_cb(const char *msg) {
    write_raw("\n[ORBIT ABORT] ");
    write_raw(msg ? msg : "(null)");
    write_raw("\n");
}

static void ggml_log_cb(enum ggml_log_level level, const char *text, void *) {
    if (!text || !text[0] || level == GGML_LOG_LEVEL_DEBUG) return;
    lock_guard<mutex> lk(log_mu);
    if (log_fd < 0) return;
    const char *tag = "";
    if (level == GGML_LOG_LEVEL_ERROR) tag = "[E] ";
    else if (level == GGML_LOG_LEVEL_WARN) tag = "[W] ";
    if (tag[0]) (void)write(log_fd, tag, 4);
    (void)write(log_fd, text, strlen(text));
}

static void init_log(const string &data_dir) {
    static bool installed = false;
    lock_guard<mutex> lk(log_mu);
    string path = data_dir + "/orbit.log";
    if (log_fd >= 0) close(log_fd);
    log_fd = open(path.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (log_fd >= 0) {
        dup2(log_fd, STDERR_FILENO);
        dup2(log_fd, STDOUT_FILENO);
        setvbuf(stderr, nullptr, _IONBF, 0);
        setvbuf(stdout, nullptr, _IONBF, 0);
    }
    if (!installed) {
        ggml_set_abort_callback(abort_cb);
        ggml_log_set(ggml_log_cb, nullptr);
        llama_log_set(ggml_log_cb, nullptr);
        struct sigaction sa{};
        sa.sa_handler = crash_handler;
        sigemptyset(&sa.sa_mask);
        sa.sa_flags = SA_RESETHAND;
        for (int i = 0; i < 5; i++) {
            sigaction(crash_sigs[i], &sa, &prev_sig[i]);
        }
        installed = true;
    }
}

static string from(JNIEnv *e, jstring s) {
    auto p = e->GetStringUTFChars(s, nullptr);
    string x(p ? p : "");
    if (p) e->ReleaseStringUTFChars(s, p);
    return x;
}

static void pin_big_cores(int threads) {
    vector<pair<long, int>> cores;
    for (int i = 0; i < 16; i++) {
        string p = "/sys/devices/system/cpu/cpu" + to_string(i) + "/cpufreq/cpuinfo_max_freq";
        ifstream f(p);
        long freq = 0;
        if (f >> freq && freq > 0) cores.push_back({freq, i});
    }
    if (cores.size() < 4) return;
    sort(cores.begin(), cores.end(), [](const auto &a, const auto &b) {
        return a.first > b.first;
    });
    // Pin to the top max(threads, 4) fastest cores so ggml workers never stall on LITTLE cores.
    int keep = min((int)cores.size(), max(threads, 4));
    cpu_set_t set;
    CPU_ZERO(&set);
    string list;
    for (int i = 0; i < keep; i++) {
        CPU_SET(cores[i].second, &set);
        if (i) list += ",";
        list += to_string(cores[i].second);
    }
    if (sched_setaffinity(0, sizeof(set), &set) == 0) {
        log_line("[ORBIT] pinned CPU affinity to big cores: [" + list + "]");
    }
}

static bool init_cpu(const string &dir, const string &data_dir) {
    static bool ready = false;
    if (ready) return true;
    g_stage = "init_cpu";
    DIR *d = opendir(dir.c_str());
    if (!d) return false;
    string best;
    int top = 0;
    while (auto f = readdir(d)) {
        string name = f->d_name;
        if (name.find("libggml-cpu-") != 0) continue;
        string path = dir + "/" + name;
        void *h = dlopen(path.c_str(), RTLD_NOW);
        if (!h) continue;
        auto score = (int (*)())dlsym(h, "ggml_backend_score");
        int n = score ? score() : 0;
        if (n > top) { top = n; best = path; }
        dlclose(h);
    }
    closedir(d);
    log_line("[ORBIT] CPU backend: " + best + " (score=" + to_string(top) + ")");
    if (best.empty() || !ggml_backend_load(best.c_str())) return false;
    llama_backend_init();
    return ready = true;
}

static void clearModel() {
    g_stage = "clear_model";
    if (ctx) llama_free(ctx);
    if (model) llama_model_free(model);
    ctx = nullptr;
    model = nullptr;
    cached.clear();
    loaded.clear();
}

extern "C" JNIEXPORT void JNICALL Java_local_orbit_Main_stopNative(JNIEnv *, jobject) {
    cancel = true;
}

extern "C" JNIEXPORT jstring JNICALL Java_local_orbit_Main_runNative(
    JNIEnv *e, jobject self,
    jstring root, jstring dataDir, jstring file, jbyteArray prompt,
    jint mode, jint threads, jint window, jint limit,
    jint gpuLayers, jboolean flashAttn, jboolean kvQ8, jboolean offloadKqv, jboolean vkFp16,
    jboolean specNgram, jboolean bench) {

    cancel = false;
    auto result = [&](const string &s) {
        g_stage = "idle";
        return e->NewStringUTF(s.c_str());
    };

    string dir = from(e, root);
    string ddir = from(e, dataDir);
    string path = from(e, file);

    init_log(ddir);
    const char *mode_names[] = {"CPU", "Vulkan", "OpenCL", "Hexagon"};
    log_line(string("[ORBIT] run mode=") + mode_names[mode >= 0 && mode < 4 ? mode : 0] +
             " threads=" + to_string(threads) +
             " ctx=" + to_string(window) +
             " ngl=" + to_string(gpuLayers) +
             " fa=" + to_string(flashAttn ? 1 : 0) +
             " kvQ8=" + to_string(kvQ8 ? 1 : 0) +
             " kqv=" + to_string(offloadKqv ? 1 : 0) +
             " vkFp16=" + to_string(vkFp16 ? 1 : 0));

    if (!init_cpu(dir, ddir)) return result("CPU backend unavailable");
    pin_big_cores(threads);

    string key = path + ":" + to_string(mode) + ":" + to_string(window) + ":" +
                 to_string(gpuLayers) + ":" + to_string(flashAttn ? 1 : 0) + ":" +
                 to_string(kvQ8 ? 1 : 0) + ":" + to_string(offloadKqv ? 1 : 0) + ":" +
                 to_string(vkFp16 ? 1 : 0);

    if (key != loaded) {
        clearModel();
        if (mode != 0 && !device[mode]) {
            g_stage = "load_backend";
            const char *backend[] = {"", "vulkan", "opencl", "hexagon"};
            if (mode == 1) {
                // Adreno 750: disable dot2 (compiler ErrorUnknown) and cap nodes/submit (prevents ErrorDeviceLost watchdog).
                setenv("GGML_VK_DISABLE_DOT2", "1", 1);
                setenv("GGML_VK_ALLOW_SYSMEM_FALLBACK", "1", 1);
                setenv("GGML_VK_MAX_NODES_PER_SUBMIT", "64", 1);
                if (!vkFp16) {
                    setenv("GGML_VK_DISABLE_F16", "1", 1);
                } else {
                    unsetenv("GGML_VK_DISABLE_F16");
                }
            }
            if (mode == 2) {
                // Adreno 750: disable buggy Q2_0 DP4A kernel (fixes corrupted output on Ternary-Bonsai-2/2.5 while keeping ~38+ tok/s).
                setenv("GGML_OPENCL_Q2_0_DENSE_DP4A", "0", 1);
            }
            if (mode == 3) {
                setenv("ADSP_LIBRARY_PATH", dir.c_str(), 1);
                setenv("GGML_HEXAGON_LIBHTP_DIR", dir.c_str(), 1);
                setenv("GGML_HEXAGON_HOSTBUF", "0", 1);
                // Hexagon HTP turbo flags: spin-poll + large op batch (unlocks 30–65 tok/s decode & 1,000–1,800 tok/s prefill!)
                setenv("GGML_HEXAGON_OPPOLL", "1", 1);
                setenv("GGML_HEXAGON_OPBATCH", "2048", 1);
                setenv("GGML_HEXAGON_VERBOSE", "1", 1);
            }
            string so_path = dir + "/libggml-" + backend[mode] + ".so";
            log_line("[ORBIT] loading backend: " + so_path);
            auto reg = ggml_backend_load(so_path.c_str());
            if (!reg || !ggml_backend_reg_dev_count(reg)) {
                log_line("[ORBIT] backend returned 0 devices");
                return result("Driver unavailable. Check Log or try CPU.");
            }
            device[mode] = ggml_backend_reg_dev_get(reg, 0);
            const char *dname = ggml_backend_dev_name(device[mode]);
            const char *ddesc = ggml_backend_dev_description(device[mode]);
            log_line(string("[ORBIT] device: ") + (dname ? dname : "?") + " (" + (ddesc ? ddesc : "?") + ")");
        }

        g_stage = "load_model";
        ggml_backend_dev_t devices[] = {device[mode], nullptr};
        auto mp = llama_model_default_params();
        if (mode != 0) {
            mp.devices = devices;
            mp.n_gpu_layers = gpuLayers < 0 ? 999 : gpuLayers;
        } else {
            mp.n_gpu_layers = 0;
        }
        log_line("[ORBIT] llama_model_load_from_file ngl=" + to_string(mp.n_gpu_layers));
        model = llama_model_load_from_file(path.c_str(), mp);
        if (!model) {
            log_line("[ORBIT] llama_model_load_from_file failed");
            return result("Cannot load GGUF. Check Log or try fewer layers / CPU.");
        }

        g_stage = "init_context";
        auto cp = llama_context_default_params();
        cp.n_ctx = window;
        cp.n_batch = 512;
        cp.n_ubatch = 512;
        cp.n_threads = threads;
        cp.n_threads_batch = threads;
        cp.offload_kqv = (mode == 2) ? true : ((mode != 0) && offloadKqv);
        cp.op_offload = (mode != 0) && (gpuLayers != 0);
        // Never leave flash_attn_type at AUTO on Vulkan/Hexagon/OpenCL:
        // Adreno OpenCL FA=AUTO cuts Ternary-Bonsai-2-9B from 12.33 -> 6.91 tok/s; DISABLED is +78% faster.
        bool use_fa = flashAttn || (kvQ8 && mode == 0);
        cp.flash_attn_type = use_fa ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
        if (kvQ8) {
            cp.type_k = GGML_TYPE_Q8_0;
            cp.type_v = use_fa ? GGML_TYPE_Q8_0 : GGML_TYPE_F16;
        }
        log_line("[ORBIT] llama_init_from_model fa=" + to_string(use_fa ? 1 : 0) +
                 " offload_kqv=" + to_string(cp.offload_kqv ? 1 : 0));
        ctx = llama_init_from_model(model, cp);
        if (!ctx) {
            log_line("[ORBIT] llama_init_from_model failed");
            clearModel();
            return result("Context failed. Check Log or try 2048 / CPU.");
        }
        loaded = key;
    }

    llama_set_n_threads(ctx, threads, threads);
    int bytes = e->GetArrayLength(prompt);
    string raw(bytes, ' ');
    e->GetByteArrayRegion(prompt, 0, bytes, (jbyte *)raw.data());

    g_stage = "tokenize";
    auto v = llama_model_get_vocab(model);
    vector<llama_token> ids(window);
    int count = llama_tokenize(v, raw.data(), bytes, ids.data(), window, false, true);
    if (count <= 0 || count >= window - 1) {
        return result("Context full. Start a new chat or increase context.");
    }
    ids.resize(count);

    auto mem = llama_get_memory(ctx);
    int pos = 0;
    if (!bench) {
        while (pos < count - 1 && pos < (int)cached.size() && ids[pos] == cached[pos]) pos++;
    }
    if (!pos || !llama_memory_seq_rm(mem, 0, pos, -1)) {
        llama_memory_clear(mem, true);
        pos = 0;
    }
    cached.resize(pos);

    using clock_t_ = chrono::steady_clock;
    g_stage = "prefill";
    int prefill_tokens = count - pos;
    auto pp_start = clock_t_::now();
    while (pos < count) {
        if (cancel) return result("Stopped");
        int n = min(512, count - pos);
        if (llama_decode(ctx, llama_batch_get_one(ids.data() + pos, n))) {
            log_line("[ORBIT] prefill llama_decode failed");
            cached.clear();
            return result("Prompt failed. Check Log or try CPU.");
        }
        pos += n;
        cached.assign(ids.begin(), ids.begin() + pos);
    }
    float pp_dt = chrono::duration<float>(clock_t_::now() - pp_start).count();
    float pp_rate = prefill_tokens / max(pp_dt, 0.0001f);
    log_line("[ORBIT] prefill " + to_string(prefill_tokens) + " tok in " +
             to_string((int)(pp_dt * 1000)) + " ms (" + to_string(pp_rate) + " tok/s)");

    auto sm = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (bench) {
        llama_sampler_chain_add(sm, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sm, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sm, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(sm, llama_sampler_init_temp(0.65f));
        llama_sampler_chain_add(sm, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    auto cb = e->GetMethodID(e->GetObjectClass(self), "piece", "([BIFF)V");
    g_stage = "decode";
    auto start = clock_t_::now();
    string status;
    auto emit_tok = [&](llama_token tok, int gen_idx) -> bool {
        char b[4096];
        int n = llama_token_to_piece(v, tok, b, sizeof b, 0, false);
        if (n < 0) { status = "Token too large"; return false; }
        auto a = e->NewByteArray(n);
        e->SetByteArrayRegion(a, 0, n, (jbyte *)b);
        float dt = chrono::duration<float>(clock_t_::now() - start).count();
        e->CallVoidMethod(self, cb, a, gen_idx, max(0, gen_idx - 1) / max(dt, 0.00001f), pp_rate);
        e->DeleteLocalRef(a);
        return !e->ExceptionCheck();
    };

    auto find_ngram = [&](int max_draft) -> vector<llama_token> {
        vector<llama_token> out;
        const int ng = 3;
        int n = (int)cached.size();
        if (n < ng + 2 || max_draft <= 0) return out;
        for (int i = n - ng - 1; i >= 0; --i) {
            bool match = true;
            for (int k = 0; k < ng; ++k) {
                if (cached[i + k] != cached[n - ng + k]) { match = false; break; }
            }
            if (match) {
                for (int k = 0; k < max_draft && i + ng + k < n; ++k) out.push_back(cached[i + ng + k]);
                return out;
            }
        }
        return out;
    };

    llama_batch sbatch = llama_batch_init(16, 0, 1);
    int generated = 0, spec_acc = 0;
    llama_token cur = llama_sampler_sample(sm, ctx, -1);

    while (generated < limit && !cancel && pos < window) {
        if (llama_vocab_is_eog(v, cur)) break;
        generated++;
        if (!emit_tok(cur, generated)) break;
        cached.push_back(cur);
        if (generated >= limit) {
            // Keep KV cache synced with the last emitted token
            if (llama_decode(ctx, llama_batch_get_one(&cur, 1)) == 0) pos++;
            break;
        }

        vector<llama_token> draft;
        if (specNgram) {
            int room = min(5, min(limit - generated, window - pos - 1));
            draft = find_ngram(room);
        }

        if (draft.empty()) {
            if (llama_decode(ctx, llama_batch_get_one(&cur, 1))) {
                log_line("[ORBIT] decode llama_decode failed at token " + to_string(generated));
                cached.clear();
                status = "Decode failed. Check Log or try CPU.";
                break;
            }
            pos++;
            cur = llama_sampler_sample(sm, ctx, -1);
        } else {
            sbatch.n_tokens = 0;
            auto push_tok = [&](llama_token tk, int p) {
                int idx = sbatch.n_tokens++;
                sbatch.token[idx] = tk;
                sbatch.pos[idx] = p;
                sbatch.n_seq_id[idx] = 1;
                sbatch.seq_id[idx][0] = 0;
                sbatch.logits[idx] = 1;
            };
            push_tok(cur, pos++);
            for (llama_token dt : draft) push_tok(dt, pos++);

            if (llama_decode(ctx, sbatch)) {
                log_line("[ORBIT] spec decode failed at token " + to_string(generated));
                cached.clear();
                status = "Decode failed. Check Log or try CPU.";
                break;
            }

            int acc = 0;
            llama_token next_tok = llama_sampler_sample(sm, ctx, 0);
            bool hit_eog = false;
            for (size_t d = 0; d < draft.size(); ++d) {
                if (next_tok == draft[d]) {
                    acc++;
                    spec_acc++;
                    if (llama_vocab_is_eog(v, next_tok)) { hit_eog = true; break; }
                    generated++;
                    if (!emit_tok(next_tok, generated)) { hit_eog = true; break; }
                    cached.push_back(next_tok);
                    if (generated >= limit) { hit_eog = true; break; }
                    next_tok = llama_sampler_sample(sm, ctx, (int)d + 1);
                } else {
                    break;
                }
            }
            if (acc < (int)draft.size()) {
                int keep_pos = pos - ((int)draft.size() - acc);
                llama_memory_seq_rm(mem, 0, keep_pos, -1);
                pos = keep_pos;
            }
            if (hit_eog) break;
            cur = next_tok;
        }
    }
    if (spec_acc > 0) {
        log_line("[ORBIT] n-gram speculation accepted " + to_string(spec_acc) + " / " + to_string(generated) + " tokens");
    }
    llama_batch_free(sbatch);
    llama_sampler_free(sm);
    if (cancel) return result("Stopped");
    return result(pos == window ? "Context full" : status);
}
