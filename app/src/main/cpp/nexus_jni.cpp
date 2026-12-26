#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <unordered_map>
#include <atomic>
#include <mutex>
#include <thread>
#include <sstream>
#include <fstream>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <cstdlib>
#include <unistd.h>
#include <sched.h>
#include <pthread.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <poll.h>
#include "llama.h"
#include "ggml-backend.h"
#include "ggml-rpc.h"

#define LOG_TAG "NexusLlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
    std::mutex g_engine_mutex;
    std::mutex g_backend_init_mutex;
    std::mutex g_err_mutex;
    std::string g_last_error;

    llama_model* g_model = nullptr;
    llama_context* g_ctx = nullptr;
    llama_sampler* g_sampler = nullptr;
    std::vector<llama_token> g_cached_tokens;
    std::unordered_map<std::string, ggml_backend_reg_t> g_registered_rpc_regs;
    std::vector<float> g_tensor_split_buf;
    std::vector<ggml_backend_dev_t> g_device_list_buf;
    std::atomic<bool> g_cancel_requested{false};
    std::atomic<bool> g_rpc_server_running{false};
    bool g_backend_initialized = false;

    void set_last_error(const std::string& msg) {
        std::lock_guard<std::mutex> lock(g_err_mutex);
        g_last_error = msg;
        if (!msg.empty()) {
            LOGE("%s", msg.c_str());
        }
    }

    std::string get_last_error() {
        std::lock_guard<std::mutex> lock(g_err_mutex);
        return g_last_error;
    }

    void ensure_backend_initialized() {
        std::lock_guard<std::mutex> lock(g_backend_init_mutex);
        if (!g_backend_initialized) {
            llama_backend_init();
            g_backend_initialized = true;
        }
    }

    long get_physical_free_ram_mb() {
        std::ifstream f("/proc/meminfo");
        std::string key;
        long value_kb = 0;
        std::string unit;
        while (f >> key >> value_kb >> unit) {
            if (key == "MemAvailable:") {
                return value_kb / 1024L;
            }
        }
        return 1200L;
    }

    std::string sanitize_endpoint(const std::string& raw) {
        std::string s = raw;
        const std::string v4mapped = "::ffff:";
        if (s.rfind(v4mapped, 0) == 0) {
            s = s.substr(v4mapped.size());
        }
        if (!s.empty() && s[0] == '/') {
            s = s.substr(1);
        }
        return s;
    }

    bool probe_tcp_endpoint(const std::string& host_port, int timeout_ms = 1800) {
        std::string clean = sanitize_endpoint(host_port);
        auto colon = clean.rfind(':');
        if (colon == std::string::npos || colon == 0 || colon + 1 >= clean.size()) return false;
        std::string host = clean.substr(0, colon);
        std::string port_str = clean.substr(colon + 1);

        struct addrinfo hints{};
        hints.ai_family = AF_UNSPEC;
        hints.ai_socktype = SOCK_STREAM;

        struct addrinfo* res = nullptr;
        if (getaddrinfo(host.c_str(), port_str.c_str(), &hints, &res) != 0 || res == nullptr) {
            return false;
        }

        bool reachable = false;
        for (struct addrinfo* rp = res; rp != nullptr; rp = rp->ai_next) {
            int sock = socket(rp->ai_family, rp->ai_socktype, rp->ai_protocol);
            if (sock < 0) continue;

            int flags = fcntl(sock, F_GETFL, 0);
            fcntl(sock, F_SETFL, flags | O_NONBLOCK);

            int rc = connect(sock, rp->ai_addr, rp->ai_addrlen);
            if (rc == 0) {
                reachable = true;
                close(sock);
                break;
            }
            if (errno == EINPROGRESS) {
                struct pollfd pfd{};
                pfd.fd = sock;
                pfd.events = POLLOUT;
                int prc = poll(&pfd, 1, timeout_ms);
                if (prc > 0 && (pfd.revents & POLLOUT)) {
                    int so_error = 0;
                    socklen_t len = sizeof(so_error);
                    if (getsockopt(sock, SOL_SOCKET, SO_ERROR, &so_error, &len) == 0 && so_error == 0) {
                        reachable = true;
                        close(sock);
                        break;
                    }
                }
            }
            close(sock);
        }
        freeaddrinfo(res);
        return reachable;
    }

    std::vector<int> get_big_core_ids() {
        long cpu_count = sysconf(_SC_NPROCESSORS_CONF);
        std::vector<int> big_ids;
        if (cpu_count <= 2) {
            for (int i = 0; i < std::max(1L, cpu_count); ++i) big_ids.push_back(i);
            return big_ids;
        }

        std::vector<long> max_freqs(cpu_count, 0L);
        long peak_freq = 0L;
        for (long i = 0; i < cpu_count; ++i) {
            std::string path = "/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpufreq/cpuinfo_max_freq";
            std::ifstream f(path);
            if (f.is_open()) {
                long khz = 0L;
                f >> khz;
                max_freqs[i] = khz;
                if (khz > peak_freq) peak_freq = khz;
            }
        }
        if (peak_freq <= 0L) {
            for (int i = 0; i < std::min(4L, cpu_count); ++i) big_ids.push_back(i);
            return big_ids;
        }
        long threshold = (peak_freq * 80L) / 100L;
        for (long i = 0; i < cpu_count; ++i) {
            if (max_freqs[i] >= threshold) big_ids.push_back(static_cast<int>(i));
        }
        if (big_ids.size() < 2) {
            big_ids.clear();
            for (int i = 0; i < std::min(4L, cpu_count); ++i) big_ids.push_back(i);
        }
        return big_ids;
    }

    void pin_calling_thread_to_big_cores(const std::vector<int>& core_ids) {
        if (core_ids.empty()) return;
        cpu_set_t cpuset;
        CPU_ZERO(&cpuset);
        for (int id : core_ids) {
            if (id >= 0 && id < CPU_SETSIZE) {
                CPU_SET(id, &cpuset);
            }
        }
        sched_setaffinity(0, sizeof(cpu_set_t), &cpuset);
    }

    void clear_affinity_mask() {
        long cpu_count = sysconf(_SC_NPROCESSORS_CONF);
        cpu_set_t cpuset;
        CPU_ZERO(&cpuset);
        for (int i = 0; i < std::min(cpu_count, static_cast<long>(CPU_SETSIZE)); ++i) {
            CPU_SET(i, &cpuset);
        }
        sched_setaffinity(0, sizeof(cpu_set_t), &cpuset);
    }

    void free_resources_locked() {
        g_cached_tokens.clear();
        if (g_sampler != nullptr) {
            llama_sampler_free(g_sampler);
            g_sampler = nullptr;
        }
        if (g_ctx != nullptr) {
            llama_free(g_ctx);
            g_ctx = nullptr;
        }
        if (g_model != nullptr) {
            llama_model_free(g_model);
            g_model = nullptr;
        }
        g_device_list_buf.clear();
        g_tensor_split_buf.clear();
    }

    struct WeightedWorker {
        std::string endpoint;
        float score;
    };

    void parse_cluster_spec(
            const std::string& spec,
            float& out_host_score,
            std::vector<WeightedWorker>& out_workers) {
        out_host_score = 500.0f;
        out_workers.clear();
        std::stringstream ss(spec);
        std::string token;
        while (std::getline(ss, token, ',')) {
            if (token.empty()) continue;
            auto eq = token.find('=');
            std::string key = eq == std::string::npos ? token : token.substr(0, eq);
            float val = 500.0f;
            if (eq != std::string::npos) {
                val = std::max(1.0f, std::strtof(token.substr(eq + 1).c_str(), nullptr));
            }
            if (key == "HOST") {
                out_host_score = val;
            } else {
                out_workers.push_back({sanitize_endpoint(key), val});
            }
        }
    }

    struct LoadTaskArgs {
        std::string model_path;
        int n_ctx;
        int n_threads;
        std::string rpc_spec;
        bool success = false;
    };

    void* load_model_worker_thread(void* raw_arg) {
        auto* args = static_cast<LoadTaskArgs*>(raw_arg);
        std::lock_guard<std::mutex> lock(g_engine_mutex);

        set_last_error("");
        ensure_backend_initialized();
        free_resources_locked();
        g_cancel_requested.store(false);

        float host_score = 500.0f;
        std::vector<WeightedWorker> workers;
        parse_cluster_spec(args->rpc_spec, host_score, workers);

        std::vector<ggml_backend_dev_t> rpc_devs;
        std::vector<float> rpc_weights;
        float total_worker_score = 0.0f;
        std::unordered_map<std::string, float> reachable_scores;

        for (const auto& w : workers) {
            if (!probe_tcp_endpoint(w.endpoint, 1800)) {
                set_last_error("Phone 2 RPC port unreachable at " + w.endpoint + " (open Phone 2 on same Wi-Fi)");
                continue;
            }
            reachable_scores[w.endpoint] = w.score;

            ggml_backend_reg_t reg = nullptr;
            auto it = g_registered_rpc_regs.find(w.endpoint);
            if (it != g_registered_rpc_regs.end() && it->second != nullptr) {
                reg = it->second;
            } else {
                reg = ggml_backend_rpc_add_server(w.endpoint.c_str());
                if (reg != nullptr) {
                    g_registered_rpc_regs[w.endpoint] = reg;
                    LOGI("Registered RPC cluster worker: %s (score=%.0f)", w.endpoint.c_str(), w.score);
                } else {
                    set_last_error("ggml_backend_rpc_add_server returned null for " + w.endpoint);
                }
            }

            if (reg != nullptr) {
                const size_t n_reg_devs = ggml_backend_reg_dev_count(reg);
                for (size_t j = 0; j < n_reg_devs; ++j) {
                    ggml_backend_dev_t dev = ggml_backend_reg_dev_get(reg, j);
                    if (dev != nullptr) {
                        rpc_devs.push_back(dev);
                        rpc_weights.push_back(w.score);
                        total_worker_score += w.score;
                        LOGI("Bound RPC device directly from reg: %s (name=%s)",
                             w.endpoint.c_str(),
                             ggml_backend_dev_name(dev) ? ggml_backend_dev_name(dev) : "RPC");
                    }
                }
            }
        }

        // Fallback enumeration across global device list (matches either name OR description)
        if (!workers.empty() && rpc_devs.empty() && !reachable_scores.empty()) {
            const size_t total_devs = ggml_backend_dev_count();
            for (size_t i = 0; i < total_devs; ++i) {
                ggml_backend_dev_t dev = ggml_backend_dev_get(i);
                if (dev == nullptr) continue;
                const char* name = ggml_backend_dev_name(dev);
                const char* desc = ggml_backend_dev_description(dev);
                if (name != nullptr && std::strncmp(name, "RPC", 3) == 0) {
                    float matched_score = 500.0f;
                    bool matched = false;
                    for (const auto& kv : reachable_scores) {
                        if (std::strstr(name, kv.first.c_str()) != nullptr ||
                            (desc != nullptr && std::strstr(desc, kv.first.c_str()) != nullptr)) {
                            matched_score = kv.second;
                            matched = true;
                            break;
                        }
                    }
                    if (matched || reachable_scores.size() == 1) {
                        if (!matched) matched_score = reachable_scores.begin()->second;
                        rpc_devs.push_back(dev);
                        rpc_weights.push_back(matched_score);
                        total_worker_score += matched_score;
                    }
                }
            }
        }

        if (!workers.empty() && rpc_devs.empty()) {
            if (get_last_error().empty()) {
                set_last_error("Phone 2 RPC server connected but exposed 0 ggml compute devices.");
            }
            args->success = false;
            return nullptr;
        }

        long phys_free_mb = get_physical_free_ram_mb();
        LOGI("STEP 1: Loading GGUF (host_phys_free=%ld MB, rpc_devs=%zu)", phys_free_mb, rpc_devs.size());

        llama_model_params model_params = llama_model_default_params();
        const bool is_case2_full_offload = (!rpc_devs.empty() && host_score <= 10.0f);

        if (!rpc_devs.empty() && total_worker_score > 0.0f) {
            g_tensor_split_buf.resize(rpc_devs.size());
            g_device_list_buf.clear();
            for (size_t i = 0; i < rpc_devs.size(); ++i) {
                g_tensor_split_buf[i] = rpc_weights[i] / total_worker_score;
                g_device_list_buf.push_back(rpc_devs[i]);
            }
            g_device_list_buf.push_back(nullptr);

            int probed_layers = 0;
            llama_model_params probe_params = llama_model_default_params();
            probe_params.vocab_only = true;
            llama_model* meta_model = llama_model_load_from_file(args->model_path.c_str(), probe_params);
            if (meta_model != nullptr) {
                probed_layers = llama_model_n_layer(meta_model);
                llama_model_free(meta_model);
            }

            int target_offload_layers = 999;
            if (!is_case2_full_offload && probed_layers > 2) {
                float worker_ratio = total_worker_score / (host_score + total_worker_score);
                worker_ratio = std::max(0.20f, std::min(0.85f, worker_ratio));
                target_offload_layers = static_cast<int>(std::lround(probed_layers * worker_ratio));
                target_offload_layers = std::max(1, std::min(probed_layers - 1, target_offload_layers));
            }

            model_params.devices = g_device_list_buf.data();
            model_params.split_mode = LLAMA_SPLIT_MODE_LAYER;
            model_params.tensor_split = g_tensor_split_buf.data();
            model_params.n_gpu_layers = target_offload_layers;

            LOGI("STEP 2: RPC bound (mode=%s, workers=%zu, layers=%d/%d, host_score=%.0f, worker_score=%.0f)",
                 is_case2_full_offload ? "CASE2_FULL_P2" : "CASE3_SPLIT",
                 rpc_devs.size(), target_offload_layers, probed_layers, host_score, total_worker_score);
        } else {
            model_params.n_gpu_layers = 0;
        }

        g_model = llama_model_load_from_file(args->model_path.c_str(), model_params);
        if (g_model == nullptr) {
            set_last_error("llama_model_load_from_file failed (insufficient RAM or unsupported GGUF quantization).");
            args->success = false;
            return nullptr;
        }

        LOGI("STEP 3: Model weights loaded, allocating KV context...");

        const auto big_cores = get_big_core_ids();
        const int big_count = static_cast<int>(big_cores.size());
        const int gen_threads = args->n_threads > 0 ? std::min(args->n_threads, big_count) : big_count;

        uint32_t safe_ctx = static_cast<uint32_t>(args->n_ctx >= 512 ? args->n_ctx : 2048);
        if (phys_free_mb < 1500L && rpc_devs.empty() && safe_ctx > 2048U) {
            safe_ctx = 2048U;
        }

        llama_context_params ctx_params = llama_context_default_params();
        ctx_params.n_ctx = safe_ctx;
        ctx_params.n_batch = rpc_devs.empty() ? 512 : 128;
        ctx_params.n_ubatch = rpc_devs.empty() ? 256 : 64;
        ctx_params.type_k = GGML_TYPE_Q8_0;
        ctx_params.type_v = GGML_TYPE_Q8_0;
        ctx_params.n_threads = gen_threads;
        ctx_params.n_threads_batch = gen_threads;
        // Distribute Q8_0 KV-cache onto RPC worker layers in both Case 2 and Case 3 so Phone 1 stays under RAM limits
        ctx_params.offload_kqv = !rpc_devs.empty();

        g_ctx = llama_init_from_model(g_model, ctx_params);
        if (g_ctx == nullptr) {
            set_last_error("Failed to allocate KV context (n_ctx=" + std::to_string(safe_ctx) + "). Try closing background apps.");
            free_resources_locked();
            args->success = false;
            return nullptr;
        }

        auto sparams = llama_sampler_chain_default_params();
        g_sampler = llama_sampler_chain_init(sparams);
        llama_sampler_chain_add(g_sampler, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(g_sampler, llama_sampler_init_top_p(0.90f, 1));
        llama_sampler_chain_add(g_sampler, llama_sampler_init_temp(0.65f));
        llama_sampler_chain_add(g_sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

        LOGI("STEP 4: Engine ready (n_ctx=%u, big_cores=%d, rpc_devs=%zu, offload_kqv=%d)",
             ctx_params.n_ctx, ctx_params.n_threads, rpc_devs.size(), ctx_params.offload_kqv ? 1 : 0);
        args->success = true;
        return nullptr;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexusai_server_ai_LlamaNativeBridge_nativeGetLastError(
        JNIEnv* env,
        jobject /* thiz */) {
    std::string err = get_last_error();
    return env->NewStringUTF(err.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexusai_server_ai_LlamaNativeBridge_nativeStartRpcWorker(
        JNIEnv* env,
        jobject /* thiz */,
        jint port,
        jstring cache_dir_jstr) {
    bool expected = false;
    if (!g_rpc_server_running.compare_exchange_strong(expected, true)) {
        return JNI_TRUE;
    }

    std::string cache_dir;
    if (cache_dir_jstr != nullptr) {
        const char* raw = env->GetStringUTFChars(cache_dir_jstr, nullptr);
        if (raw != nullptr) {
            cache_dir = raw;
            env->ReleaseStringUTFChars(cache_dir_jstr, raw);
        }
    }

    const int bind_port = port > 0 ? port : 50052;
    std::thread([bind_port, cache_dir]() {
        ensure_backend_initialized();

        const auto big_cores = get_big_core_ids();
        pin_calling_thread_to_big_cores(big_cores);
        const size_t threads = static_cast<size_t>(std::max(2, static_cast<int>(big_cores.size())));
        std::string endpoint = "0.0.0.0:" + std::to_string(bind_port);

        ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        if (cpu_dev == nullptr && ggml_backend_dev_count() > 0) {
            cpu_dev = ggml_backend_dev_get(0);
        }
        if (cpu_dev == nullptr) {
            LOGE("No ggml CPU device available for RPC worker");
            g_rpc_server_running.store(false);
            return;
        }

        LOGI("Starting ggml-rpc worker on %s (threads=%zu, phys_free=%ld MB)",
             endpoint.c_str(), threads, get_physical_free_ram_mb());

        ggml_backend_rpc_start_server(
            endpoint.c_str(),
            cache_dir.empty() ? nullptr : cache_dir.c_str(),
            threads,
            1,
            &cpu_dev
        );

        g_rpc_server_running.store(false);
    }).detach();

    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexusai_server_ai_LlamaNativeBridge_nativeLoadModel(
        JNIEnv* env,
        jobject /* thiz */,
        jstring model_path_jstr,
        jint n_ctx,
        jint n_threads,
        jstring rpc_servers_jstr) {
    if (model_path_jstr == nullptr) return JNI_FALSE;

    const char* raw_path = env->GetStringUTFChars(model_path_jstr, nullptr);
    if (raw_path == nullptr) return JNI_FALSE;
    std::string model_path(raw_path);
    env->ReleaseStringUTFChars(model_path_jstr, raw_path);

    std::string rpc_spec;
    if (rpc_servers_jstr != nullptr) {
        const char* raw_rpc = env->GetStringUTFChars(rpc_servers_jstr, nullptr);
        if (raw_rpc != nullptr) {
            rpc_spec = raw_rpc;
            env->ReleaseStringUTFChars(rpc_servers_jstr, raw_rpc);
        }
    }

    LoadTaskArgs args{model_path, n_ctx, n_threads, rpc_spec, false};

    pthread_t loader_thread;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 8 * 1024 * 1024);

    if (pthread_create(&loader_thread, &attr, load_model_worker_thread, &args) == 0) {
        pthread_join(loader_thread, nullptr);
        pthread_attr_destroy(&attr);
    } else {
        pthread_attr_destroy(&attr);
        load_model_worker_thread(&args);
    }

    return args.success ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexusai_server_ai_LlamaNativeBridge_nativeUnloadModel(
        JNIEnv* /* env */,
        jobject /* thiz */) {
    g_cancel_requested.store(true);
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    free_resources_locked();
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexusai_server_ai_LlamaNativeBridge_nativeCancelGeneration(
        JNIEnv* /* env */,
        jobject /* thiz */) {
    g_cancel_requested.store(true);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexusai_server_ai_LlamaNativeBridge_nativeGenerateStream(
        JNIEnv* env,
        jobject /* thiz */,
        jstring prompt_jstr,
        jint max_tokens,
        jobject callback_obj) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    if (g_model == nullptr || g_ctx == nullptr || g_sampler == nullptr) {
        return -1;
    }

    g_cancel_requested.store(false);
    llama_sampler_reset(g_sampler);

    const char* raw_prompt = env->GetStringUTFChars(prompt_jstr, nullptr);
    if (raw_prompt == nullptr) return -2;
    std::string prompt(raw_prompt);
    env->ReleaseStringUTFChars(prompt_jstr, raw_prompt);

    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    const int n_prompt_estimate = static_cast<int>(prompt.size()) + 16;
    std::vector<llama_token> prompt_tokens(n_prompt_estimate);

    int n_tokens = llama_tokenize(
        vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        prompt_tokens.data(),
        static_cast<int32_t>(prompt_tokens.size()),
        true,
        true
    );
    if (n_tokens < 0) {
        prompt_tokens.resize(-n_tokens);
        n_tokens = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            prompt_tokens.data(),
            static_cast<int32_t>(prompt_tokens.size()),
            true,
            true
        );
    }
    if (n_tokens <= 0) return -3;
    prompt_tokens.resize(n_tokens);

    const int n_ctx = static_cast<int>(llama_n_ctx(g_ctx));
    const int reserve_gen = std::min(std::max(128, static_cast<int>(max_tokens)), n_ctx / 3);
    const int max_prompt_budget = std::max(256, n_ctx - reserve_gen - 16);

    if (static_cast<int>(prompt_tokens.size()) > max_prompt_budget) {
        const int keep_head = std::min(220, max_prompt_budget / 4);
        const int keep_tail = max_prompt_budget - keep_head;
        std::vector<llama_token> compacted;
        compacted.reserve(max_prompt_budget);
        compacted.insert(compacted.end(), prompt_tokens.begin(), prompt_tokens.begin() + keep_head);
        compacted.insert(compacted.end(), prompt_tokens.end() - keep_tail, prompt_tokens.end());
        prompt_tokens.swap(compacted);
    }

    const int projected_total = static_cast<int>(prompt_tokens.size()) + reserve_gen;
    if (projected_total >= n_ctx - 8 && g_cached_tokens.size() > 256) {
        const llama_pos keep_sys = 192;
        const llama_pos drop_end = static_cast<llama_pos>(g_cached_tokens.size() / 2);
        if (drop_end > keep_sys + 32) {
            const llama_pos shift = drop_end - keep_sys;
            llama_memory_seq_rm(llama_get_memory(g_ctx), 0, keep_sys, drop_end);
            llama_memory_seq_add(llama_get_memory(g_ctx), 0, drop_end, -1, -shift);
            g_cached_tokens.erase(g_cached_tokens.begin() + keep_sys, g_cached_tokens.begin() + drop_end);
        }
    }

    size_t common_prefix = 0;
    const size_t max_check = std::min(g_cached_tokens.size(), prompt_tokens.size());
    while (common_prefix < max_check && g_cached_tokens[common_prefix] == prompt_tokens[common_prefix]) {
        common_prefix++;
    }
    if (common_prefix == prompt_tokens.size() && common_prefix > 0) {
        common_prefix--;
    }

    if (common_prefix == 0) {
        llama_memory_clear(llama_get_memory(g_ctx), true);
    } else if (common_prefix < g_cached_tokens.size()) {
        llama_memory_seq_rm(llama_get_memory(g_ctx), 0, static_cast<llama_pos>(common_prefix), -1);
    }

    const auto big_cores = get_big_core_ids();
    pin_calling_thread_to_big_cores(big_cores);

    const int eval_count = static_cast<int>(prompt_tokens.size() - common_prefix);
    if (eval_count > 0) {
        const int chunk_size = 256;
        int offset = static_cast<int>(common_prefix);
        const int total_tokens = static_cast<int>(prompt_tokens.size());
        while (offset < total_tokens) {
            if (g_cancel_requested.load()) {
                clear_affinity_mask();
                return 0;
            }
            const int step = std::min(chunk_size, total_tokens - offset);
            llama_batch batch = llama_batch_get_one(prompt_tokens.data() + offset, step);
            const int rc = llama_decode(g_ctx, batch);
            if (rc != 0) {
                LOGE("Prompt decode failed at offset=%d/%d (rc=%d)", offset, total_tokens, rc);
                llama_memory_clear(llama_get_memory(g_ctx), true);
                g_cached_tokens.clear();
                clear_affinity_mask();
                return -5;
            }
            offset += step;
        }
    }

    g_cached_tokens = prompt_tokens;

    jclass cb_class = env->GetObjectClass(callback_obj);
    jmethodID on_token_mid = env->GetMethodID(cb_class, "onToken", "(Ljava/lang/String;)Z");
    if (on_token_mid == nullptr) {
        clear_affinity_mask();
        return -6;
    }

    int generated = 0;
    const int limit = max_tokens > 0 ? max_tokens : 256;

    while (generated < limit) {
        if (g_cancel_requested.load()) {
            break;
        }

        llama_token next_token = llama_sampler_sample(g_sampler, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, next_token)) {
            break;
        }

        char piece[256];
        int n_chars = llama_token_to_piece(vocab, next_token, piece, sizeof(piece) - 1, 0, false);
        if (n_chars > 0) {
            piece[n_chars] = '\0';
            jstring token_jstr = env->NewStringUTF(piece);
            if (token_jstr != nullptr) {
                jboolean keep_going = env->CallBooleanMethod(callback_obj, on_token_mid, token_jstr);
                env->DeleteLocalRef(token_jstr);
                if (!keep_going) {
                    g_cancel_requested.store(true);
                    break;
                }
            }
        }

        g_cached_tokens.push_back(next_token);
        generated++;
        if (static_cast<int>(g_cached_tokens.size()) >= n_ctx - 4) {
            break;
        }

        llama_batch next_batch = llama_batch_get_one(&next_token, 1);
        if (llama_decode(g_ctx, next_batch) != 0) {
            clear_affinity_mask();
            return -7;
        }
    }

    clear_affinity_mask();
    return generated;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexusai_server_ai_LlamaNativeBridge_nativeGetRuntimeStats(
        JNIEnv* env,
        jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    long free_mb = get_physical_free_ram_mb();
    size_t rpc_count = g_registered_rpc_regs.size();
    bool loaded = (g_model != nullptr && g_ctx != nullptr);
    int ctx_len = loaded ? static_cast<int>(llama_n_ctx(g_ctx)) : 0;
    int cached = static_cast<int>(g_cached_tokens.size());
    std::string summary = "free_ram=" + std::to_string(free_mb) + "MB"
        + " | rpc_nodes=" + std::to_string(rpc_count)
        + " | ctx=" + std::to_string(cached) + "/" + std::to_string(ctx_len);
    return env->NewStringUTF(summary.c_str());
}
