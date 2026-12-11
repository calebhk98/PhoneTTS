#include <jni.h>
#include <llama.h>

#include <algorithm>
#include <memory>
#include <stdexcept>
#include <vector>

namespace {

struct Stack {
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> context{nullptr, llama_free};
    llama_batch batch{};
    int width;
    int capacity;
    int sequences;
    int result_width;
    bool embeddings;

    Stack(const char *path, int dim, int cells, int rows, int seqs, int threads,
          bool output_embeddings, bool flash)
        : width(dim), capacity(rows), sequences(seqs), embeddings(output_embeddings) {
        static const bool initialized = [] { llama_backend_init(); return true; }();
        (void) initialized;
        ggml_backend_dev_t devices[] = {nullptr};
        auto model_params = llama_model_default_params();
        model_params.devices = devices;
        model_params.n_gpu_layers = 0;
        model_params.use_mmap = true;
        model.reset(llama_model_load_from_file(path, model_params));
        if (!model || llama_model_n_embd(model.get()) != dim) {
            throw std::runtime_error("Could not load VoXtream3 GGUF or embedding width differs");
        }
        auto params = llama_context_default_params();
        params.n_ctx = cells;
        params.n_batch = rows;
        params.n_ubatch = rows;
        params.n_seq_max = seqs;
        params.n_outputs_max = rows;
        params.n_threads = threads;
        params.n_threads_batch = threads;
        params.embeddings = embeddings;
        params.pooling_type = LLAMA_POOLING_TYPE_NONE;
        params.type_k = GGML_TYPE_F16;
        params.type_v = GGML_TYPE_F16;
        params.flash_attn_type = flash ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
        params.kv_unified = true;
        params.no_perf = true;
        context.reset(llama_init_from_model(model.get(), params));
        if (!context) throw std::runtime_error("Could not allocate VoXtream3 GGUF context");
        result_width = embeddings ? dim : llama_vocab_n_tokens(llama_model_get_vocab(model.get()));
        batch = llama_batch_init(rows, dim, 1);
    }

    ~Stack() { llama_batch_free(batch); }

    llama_memory_t memory() const { return llama_get_memory(context.get()); }

    // Upstream approximates exp(bias) via copied prompt KV cells. The caller invokes
    // this when the current sequences contain only acoustic prompt positions.
    void savePromptCopies(int copies, int streams) {
        for (int stream = 0; stream < streams; ++stream) {
            const size_t size = llama_state_seq_get_size(context.get(), stream);
            std::vector<uint8_t> bytes(size);
            if (size == 0 || llama_state_seq_get_data(context.get(), bytes.data(), size, stream) != size) {
                throw std::runtime_error("Could not save VoXtream3 prompt KV");
            }
            for (int copy = 0; copy < copies; ++copy) {
                int auxiliary = streams + stream * copies + copy;
                if (llama_state_seq_set_data(context.get(), bytes.data(), size, auxiliary) != size) {
                    throw std::runtime_error("Could not duplicate VoXtream3 prompt KV");
                }
            }
        }
    }

    void applyPromptBias(int prompt_length, int copies, int streams) {
        for (int stream = 0; stream < streams; ++stream) {
            for (int copy = 0; copy < copies; ++copy) {
                const int auxiliary = streams + stream * copies + copy;
                llama_memory_seq_cp(memory(), auxiliary, stream, 0, prompt_length);
            }
        }
    }
};

void fail(JNIEnv *env, const char *message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}

Stack &stack(jlong address) {
    return *reinterpret_cast<Stack *>(address);
}

}  // namespace

#define BRIDGE(name) Java_com_phonetts_engines_voxtream3_LlamaNative_##name

extern "C" JNIEXPORT jlong JNICALL BRIDGE(open)(JNIEnv *env, jclass, jstring path,
        jintArray dimensions, jboolean emb, jboolean flash) {
    constexpr int dimension_count = 5;
    jint dim[dimension_count]; // width, KV cells, batch rows, sequences, threads
    if (env->GetArrayLength(dimensions) != dimension_count) {
        fail(env, "VoXtream3 GGUF context received an invalid configuration");
        return 0;
    }
    env->GetIntArrayRegion(dimensions, 0, dimension_count, dim);
    if (env->ExceptionCheck()) return 0;
    const char *name = env->GetStringUTFChars(path, nullptr);
    if (!name) return 0;
    jlong result = 0;
    try {
        result = reinterpret_cast<jlong>(new Stack(name, dim[0], dim[1], dim[2], dim[3], dim[4], emb, flash));
    } catch (const std::exception &error) {
        fail(env, error.what());
    }
    env->ReleaseStringUTFChars(path, name);
    return result;
}

extern "C" JNIEXPORT jfloatArray JNICALL BRIDGE(run)(JNIEnv *env, jclass, jlong address,
        jfloatArray input, jint start, jint streams, jint output_rows) {
    Stack &s = stack(address);
    const int length = env->GetArrayLength(input);
    const int rows = length / s.width;
    if (rows <= 0 || rows > s.capacity || rows * s.width != length || streams <= 0 ||
        streams > s.sequences || rows % streams || output_rows < 0 || output_rows > rows) {
        fail(env, "VoXtream3 GGUF received an invalid embedding batch");
        return nullptr;
    }
    env->GetFloatArrayRegion(input, 0, length, s.batch.embd);
    if (env->ExceptionCheck()) return nullptr;
    s.batch.n_tokens = rows;
    for (int row = 0; row < rows; ++row) {
        s.batch.pos[row] = start + row / streams;
        s.batch.n_seq_id[row] = 1;
        s.batch.seq_id[row][0] = row % streams;
        s.batch.logits[row] = row >= rows - output_rows;
    }
    if (llama_decode(s.context.get(), s.batch) != 0) {
        fail(env, "llama_decode failed in VoXtream3");
        return nullptr;
    }
    const int count = output_rows * s.result_width;
    auto result = env->NewFloatArray(count);
    if (!result || count == 0) return result;
    const auto *values = s.embeddings ? llama_get_embeddings(s.context.get()) : llama_get_logits(s.context.get());
    if (!values) {
        fail(env, "VoXtream3 GGUF returned no output rows");
        return nullptr;
    }
    env->SetFloatArrayRegion(result, 0, count, values);
    return result;
}

extern "C" JNIEXPORT void JNICALL BRIDGE(clear)(JNIEnv *, jclass, jlong address) {
    llama_memory_clear(stack(address).memory(), false);
}

extern "C" JNIEXPORT void JNICALL BRIDGE(dropBefore)(JNIEnv *env, jclass, jlong address, jint position) {
    if (!llama_memory_seq_rm(stack(address).memory(), 0, -1, position)) {
        fail(env, "Could not trim the Mimi decoder cache");
    }
}

extern "C" JNIEXPORT void JNICALL BRIDGE(savePromptCopies)(JNIEnv *env, jclass, jlong address, jint copies, jint streams) {
    try {
        stack(address).savePromptCopies(copies, streams);
    } catch (const std::exception &error) {
        fail(env, error.what());
    }
}

extern "C" JNIEXPORT void JNICALL BRIDGE(applyPromptBias)(JNIEnv *, jclass, jlong address,
        jint prompt_length, jint copies, jint streams) {
    stack(address).applyPromptBias(prompt_length, copies, streams);
}

extern "C" JNIEXPORT void JNICALL BRIDGE(close)(JNIEnv *, jclass, jlong address) {
    delete reinterpret_cast<Stack *>(address);
}
