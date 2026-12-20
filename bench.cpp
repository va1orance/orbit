#include "llama.h"
#include <dlfcn.h>
#include <dirent.h>
#include <sched.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>
#include <algorithm>
#include <chrono>

using namespace std;

static void pin_big_cores(int threads) {
    vector<pair<long, int>> cores;
    for (int i = 0; i < 16; i++) {
        ifstream f("/sys/devices/system/cpu/cpu" + to_string(i) + "/cpufreq/cpuinfo_max_freq");
        long freq = 0;
        if (f >> freq && freq > 0) cores.push_back({freq, i});
    }
    if (cores.size() < 4) return;
    sort(cores.begin(), cores.end(), [](const auto &a, const auto &b) { return a.first > b.first; });
    int keep = min((int)cores.size(), max(threads, 4));
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < keep; i++) CPU_SET(cores[i].second, &set);
    sched_setaffinity(0, sizeof(set), &set);
}

static bool load_best_cpu(const string &dir) {
    DIR *d = opendir(dir.c_str());
    if (!d) return false;
    string best; int top = 0;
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
    return !best.empty() && ggml_backend_load(best.c_str()) != nullptr;
}

static vector<llama_token> find_ngram_draft(const vector<llama_token> &hist, int max_draft = 5, int ngram = 3) {
    vector<llama_token> out;
    if ((int)hist.size() < ngram + 2) return out;
    int n = (int)hist.size();
    for (int i = n - ngram - 1; i >= 0; --i) {
        bool match = true;
        for (int k = 0; k < ngram; ++k) {
            if (hist[i + k] != hist[n - ngram + k]) { match = false; break; }
        }
        if (match) {
            for (int k = 0; k < max_draft && i + ngram + k < n; ++k) {
                out.push_back(hist[i + ngram + k]);
            }
            return out;
        }
    }
    return out;
}

static llama_token argmax_logits(const float *logits, int n_vocab) {
    int best = 0;
    float best_v = logits[0];
    for (int i = 1; i < n_vocab; ++i) {
        if (logits[i] > best_v) { best_v = logits[i]; best = i; }
    }
    return best;
}

int main(int argc, char **argv) {
    string libdir = "/data/local/tmp/orbit-libs";
    string model_path;
    int mode = 2, threads = 6, fa = 2, kqv = 1, kvq8 = 0, ngram = 0, n_gen = 64, ngl = 999, ctx_sz = 2048;
    string prompt = "<|im_start|>user\nCount from 1 to 60 separated by commas.<|im_end|>\n<|im_start|>assistant\n";

    for (int i = 1; i < argc; ++i) {
        string a = argv[i];
        auto next = [&]() -> string { return (i + 1 < argc) ? argv[++i] : ""; };
        if (a == "--libdir") libdir = next();
        else if (a == "--model") model_path = next();
        else if (a == "--mode") mode = stoi(next());
        else if (a == "--threads") threads = stoi(next());
        else if (a == "--fa") fa = stoi(next());
        else if (a == "--kqv") kqv = stoi(next());
        else if (a == "--kvq8") kvq8 = stoi(next());
        else if (a == "--ngram") ngram = stoi(next());
        else if (a == "--tokens") n_gen = stoi(next());
        else if (a == "--ngl") ngl = stoi(next());
        else if (a == "--ctx") ctx_sz = stoi(next());
        else if (a == "--prompt") prompt = next();
    }
    if (model_path.empty()) { fprintf(stderr, "missing --model\n"); return 1; }

    ggml_log_set([](enum ggml_log_level, const char *, void *) {}, nullptr);
    llama_log_set([](enum ggml_log_level, const char *, void *) {}, nullptr);

    if (!load_best_cpu(libdir)) { fprintf(stderr, "cpu load fail\n"); return 2; }
    llama_backend_init();
    pin_big_cores(threads);

    ggml_backend_dev_t dev = nullptr;
    if (mode != 0) {
        const char *bname[] = {"", "vulkan", "opencl", "hexagon"};
        if (mode == 1) {
            setenv("GGML_VK_DISABLE_DOT2", "1", 1);
            setenv("GGML_VK_ALLOW_SYSMEM_FALLBACK", "1", 1);
            setenv("GGML_VK_MAX_NODES_PER_SUBMIT", "64", 1);
        } else if (mode == 3) {
            setenv("ADSP_LIBRARY_PATH", libdir.c_str(), 1);
            setenv("GGML_HEXAGON_LIBHTP_DIR", libdir.c_str(), 1);
            setenv("GGML_HEXAGON_HOSTBUF", "0", 1);
        }
        auto reg = ggml_backend_load((libdir + "/libggml-" + bname[mode] + ".so").c_str());
        if (!reg || !ggml_backend_reg_dev_count(reg)) { fprintf(stderr, "backend %d unavailable\n", mode); return 3; }
        dev = ggml_backend_reg_dev_get(reg, 0);
    }

    ggml_backend_dev_t devs[] = {dev, nullptr};
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = (mode == 0) ? 0 : ngl;
    if (mode != 0) mp.devices = devs;
    auto *model = llama_model_load_from_file(model_path.c_str(), mp);
    if (!model) { fprintf(stderr, "model load fail\n"); return 4; }

    auto cp = llama_context_default_params();
    cp.n_ctx = ctx_sz;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    cp.offload_kqv = (mode != 0) && (kqv != 0);
    cp.op_offload = (mode != 0) && (ngl != 0);
    cp.flash_attn_type = (fa == 2) ? LLAMA_FLASH_ATTN_TYPE_AUTO :
                         (fa == 1) ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    if (kvq8) {
        cp.type_k = GGML_TYPE_Q8_0;
        cp.type_v = (fa == 1) ? GGML_TYPE_Q8_0 : GGML_TYPE_F16;
    }
    auto *ctx = llama_init_from_model(model, cp);
    if (!ctx) { fprintf(stderr, "ctx fail\n"); return 5; }

    auto *vocab = llama_model_get_vocab(model);
    int n_vocab = llama_vocab_n_tokens(vocab);
    vector<llama_token> toks(prompt.size() + 32);
    int n_tok = llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(), toks.data(), (int)toks.size(), false, true);
    if (n_tok <= 0) { fprintf(stderr, "tokenize fail\n"); return 6; }
    toks.resize(n_tok);

    auto t0 = chrono::steady_clock::now();
    llama_batch batch = llama_batch_init(512, 0, 1);
    for (int i = 0; i < n_tok; ++i) {
        batch.token[i] = toks[i];
        batch.pos[i] = i;
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i] = (i == n_tok - 1) ? 1 : 0;
    }
    batch.n_tokens = n_tok;
    if (llama_decode(ctx, batch) != 0) { fprintf(stderr, "prefill fail\n"); return 7; }
    auto t1 = chrono::steady_clock::now();

    vector<llama_token> hist = toks;
    int pos = n_tok;
    int generated = 0, accepted_draft = 0, steps = 0;
    string out_text;
    llama_token cur = argmax_logits(llama_get_logits_ith(ctx, n_tok - 1), n_vocab);

    auto g0 = chrono::steady_clock::now();
    while (generated < n_gen) {
        if (llama_vocab_is_eog(vocab, cur)) break;
        hist.push_back(cur);
        char buf[128];
        int m = llama_token_to_piece(vocab, cur, buf, sizeof(buf), 0, true);
        if (m > 0 && out_text.size() < 120) out_text.append(buf, m);
        generated++;
        if (generated >= n_gen) break;

        vector<llama_token> draft;
        if (ngram) draft = find_ngram_draft(hist, min(5, n_gen - generated), 3);

        batch.n_tokens = 0;
        auto add_tok = [&](llama_token t, int p, int8_t logit) {
            int idx = batch.n_tokens++;
            batch.token[idx] = t;
            batch.pos[idx] = p;
            batch.n_seq_id[idx] = 1;
            batch.seq_id[idx][0] = 0;
            batch.logits[idx] = logit;
        };

        add_tok(cur, pos++, 1);
        for (size_t d = 0; d < draft.size(); ++d) {
            add_tok(draft[d], pos++, 1);
        }
        steps++;
        if (llama_decode(ctx, batch) != 0) { fprintf(stderr, "decode fail\n"); return 8; }

        if (draft.empty()) {
            cur = argmax_logits(llama_get_logits_ith(ctx, 0), n_vocab);
        } else {
            int acc = 0;
            llama_token next_tok = argmax_logits(llama_get_logits_ith(ctx, 0), n_vocab);
            for (size_t d = 0; d < draft.size(); ++d) {
                if (next_tok == draft[d]) {
                    acc++;
                    accepted_draft++;
                    hist.push_back(next_tok);
                    int m2 = llama_token_to_piece(vocab, next_tok, buf, sizeof(buf), 0, true);
                    if (m2 > 0 && out_text.size() < 120) out_text.append(buf, m2);
                    generated++;
                    if (generated >= n_gen || llama_vocab_is_eog(vocab, next_tok)) {
                        next_tok = llama_vocab_eos(vocab);
                        break;
                    }
                    next_tok = argmax_logits(llama_get_logits_ith(ctx, (int)d + 1), n_vocab);
                } else {
                    break;
                }
            }
            if (acc < (int)draft.size()) {
                int keep_pos = pos - ((int)draft.size() - acc);
                llama_memory_seq_rm(llama_get_memory(ctx), 0, keep_pos, -1);
                pos = keep_pos;
            }
            cur = next_tok;
        }
    }
    auto g1 = chrono::steady_clock::now();

    double pp_s = chrono::duration<double>(t1 - t0).count();
    double tg_s = chrono::duration<double>(g1 - g0).count();
    for (char &c : out_text) if (c == '\n' || c == '\r') c = ' ';
    printf("RESULT pp=%.2f tg=%.2f gen=%d steps=%d acc=%d out=\"%s\"\n",
           n_tok / max(pp_s, 1e-6),
           generated / max(tg_s, 1e-6),
           generated, steps, accepted_draft, out_text.c_str());

    llama_batch_free(batch);
    llama_free(ctx);
    llama_model_free(model);
    return 0;
}
