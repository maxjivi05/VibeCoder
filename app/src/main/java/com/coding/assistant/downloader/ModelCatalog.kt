package com.coding.assistant.downloader

data class CatalogModel(
    val id: String,
    val name: String,
    val family: String,
    val description: String,
    val hfRepo: String,
    val fileName: String,
    val parameterCount: String,
    val quantization: String,
    val contextSize: Int,
    val fileSizeBytes: Long,
    val minRamMb: Int,
    val license: String,
    val supportedBackends: List<String> = listOf("CPU", "GPU"),
    // Multimodal projector (mmproj) — the vision/audio encoder that must sit next to the
    // .gguf for image/audio analysis to work. Downloaded alongside the model (best-effort).
    // Null for text-only models. Without it the engine can't see images and would otherwise
    // hallucinate descriptions, so it's a required companion for multimodal models.
    val mmprojRepo: String? = null,
    val mmprojFile: String? = null,
)

object ModelCatalog {
    /**
     * Every catalog entry, including ones the current engine cannot load — see [models].
     */
    private val allModels: List<CatalogModel> = listOf(
        CatalogModel(
            id = "gemma-4-E4B-npu",
            name = "Gemma 4 E4B (NPU)",
            family = "Gemma",
            description = "Gemma 4 E4B in q4_0 GGUF — runs on the Snapdragon Hexagon NPU via llama.cpp (~13 tok/s on 8 Elite). Recommended.",
            hfRepo = "google/gemma-4-E4B-it-qat-q4_0-gguf",
            fileName = "gemma-4-E4B_q4_0-it.gguf",
            parameterCount = "9B (E4B)",
            quantization = "q4_0 (QAT)",
            contextSize = 32768,
            fileSizeBytes = 5_154_939_136L,
            minRamMb = 6144,
            license = "Gemma",
            supportedBackends = listOf("NPU", "CPU"),
            // Gemma 4 E4B is multimodal — pull its vision/audio projector so images and
            // audio actually work (otherwise the model can't see attachments).
            mmprojRepo = "google/gemma-4-E4B-it-qat-q4_0-gguf",
            mmprojFile = "mmproj-gemma-4-E4B-it-Q8_0.gguf",
        ),
        // --- NPU-capable models (Q4_0 / MXFP4 — repacked onto the Hexagon HTP) ---
        // Ordered by capability. The Hexagon backend accelerates MUL_MAT for ANY
        // architecture as long as the weights are Q4_0/Q8_0/MXFP4; K-quants run on CPU.
        // All URLs verified downloadable from Hugging Face.
        CatalogModel(
            id = "qwen3-4b-2507-npu",
            name = "Qwen3 4B Instruct 2507 (NPU)",
            family = "Qwen",
            description = "Latest Qwen3 4B — excellent coding & reasoning, fits one HTP session. Runs on the Hexagon NPU (Q4_0).",
            hfRepo = "unsloth/Qwen3-4B-Instruct-2507-GGUF",
            fileName = "Qwen3-4B-Instruct-2507-Q4_0.gguf",
            parameterCount = "4B",
            quantization = "q4_0",
            contextSize = 32768,
            fileSizeBytes = 2_375_000_000L,
            minRamMb = 5120,
            license = "Apache 2.0",
            supportedBackends = listOf("NPU", "CPU"),
        ),
        CatalogModel(
            id = "qwen2.5-coder-7b-npu",
            name = "Qwen2.5 Coder 7B (NPU)",
            family = "Qwen",
            description = "Dedicated coding model — the strongest coder here. 7B uses two HTP sessions; best on 12GB+ devices. Runs on the Hexagon NPU (Q4_0).",
            hfRepo = "bartowski/Qwen2.5-Coder-7B-Instruct-GGUF",
            fileName = "Qwen2.5-Coder-7B-Instruct-Q4_0.gguf",
            parameterCount = "7B",
            quantization = "q4_0",
            contextSize = 32768,
            fileSizeBytes = 4_444_000_000L,
            minRamMb = 8192,
            license = "Apache 2.0",
            supportedBackends = listOf("NPU", "CPU"),
        ),
        CatalogModel(
            id = "qwen2.5-7b-npu",
            name = "Qwen2.5 7B Instruct (NPU)",
            family = "Qwen",
            description = "Strong general-purpose 7B with 32K context. Two HTP sessions; best on 12GB+ devices. Runs on the Hexagon NPU (Q4_0).",
            hfRepo = "bartowski/Qwen2.5-7B-Instruct-GGUF",
            fileName = "Qwen2.5-7B-Instruct-Q4_0.gguf",
            parameterCount = "7B",
            quantization = "q4_0",
            contextSize = 32768,
            fileSizeBytes = 4_444_000_000L,
            minRamMb = 8192,
            license = "Apache 2.0",
            supportedBackends = listOf("NPU", "CPU"),
        ),
        CatalogModel(
            id = "llama-3.2-3b-npu",
            name = "Llama 3.2 3B Instruct (NPU)",
            family = "Llama",
            description = "Meta's Llama 3.2 3B — fast, capable general assistant, fits one HTP session. Runs on the Hexagon NPU (Q4_0).",
            hfRepo = "bartowski/Llama-3.2-3B-Instruct-GGUF",
            fileName = "Llama-3.2-3B-Instruct-Q4_0.gguf",
            parameterCount = "3B",
            quantization = "q4_0",
            contextSize = 32768,
            fileSizeBytes = 1_921_000_000L,
            minRamMb = 4096,
            license = "Llama 3.2",
            supportedBackends = listOf("NPU", "CPU"),
        ),
        CatalogModel(
            id = "qwen2.5-3b-npu",
            name = "Qwen2.5 3B Instruct (NPU)",
            family = "Qwen",
            description = "Well-rounded 3B with 32K context — quick on a single HTP session. Runs on the Hexagon NPU (Q4_0).",
            hfRepo = "bartowski/Qwen2.5-3B-Instruct-GGUF",
            fileName = "Qwen2.5-3B-Instruct-Q4_0.gguf",
            parameterCount = "3B",
            quantization = "q4_0",
            contextSize = 32768,
            fileSizeBytes = 1_827_000_000L,
            minRamMb = 4096,
            license = "Qwen",
            supportedBackends = listOf("NPU", "CPU"),
        ),
        CatalogModel(
            id = "llama-3.2-1b-npu",
            name = "Llama 3.2 1B Instruct (NPU)",
            family = "Llama",
            description = "Tiny & very fast (~50 tok/s on 8 Elite) — great for quick tasks and low-RAM devices. Runs on the Hexagon NPU (Q4_0).",
            hfRepo = "bartowski/Llama-3.2-1B-Instruct-GGUF",
            fileName = "Llama-3.2-1B-Instruct-Q4_0.gguf",
            parameterCount = "1B",
            quantization = "q4_0",
            contextSize = 32768,
            fileSizeBytes = 773_000_000L,
            minRamMb = 2560,
            license = "Llama 3.2",
            supportedBackends = listOf("NPU", "CPU"),
        ),
        CatalogModel(
            id = "gpt-oss-20b-npu",
            name = "GPT-OSS 20B (NPU)",
            family = "GPT-OSS",
            description = "Most capable here — 20B MoE (MXFP4) split across four HTP sessions. Needs a 16GB device. Runs on the Hexagon NPU.",
            hfRepo = "ggml-org/gpt-oss-20b-GGUF",
            fileName = "gpt-oss-20b-mxfp4.gguf",
            parameterCount = "20B (MoE)",
            quantization = "mxfp4",
            contextSize = 32768,
            fileSizeBytes = 12_109_000_000L,
            minRamMb = 14336,
            license = "Apache 2.0",
            supportedBackends = listOf("NPU", "CPU"),
        ),
        CatalogModel(
            id = "gemma-4-E4B",
            name = "Gemma 4 E4B",
            family = "Gemma",
            description = "Google's most capable on-device model with 128K context and tool use. Best overall for agentic coding.",
            hfRepo = "litert-community/gemma-4-E4B-it-litert-lm",
            fileName = "gemma-4-E4B-it.litertlm",
            parameterCount = "9B (E4B)",
            quantization = "int4 blockwise",
            contextSize = 131072,
            fileSizeBytes = 3_660_000_000L,
            minRamMb = 6144,
            license = "Apache 2.0",
            supportedBackends = listOf("CPU", "GPU", "NPU"),
        ),
        CatalogModel(
            id = "gemma-4-E2B",
            name = "Gemma 4 E2B",
            family = "Gemma",
            description = "Lighter Gemma 4 variant with 128K context. Great balance of speed and capability.",
            hfRepo = "litert-community/gemma-4-E2B-it-litert-lm",
            fileName = "gemma-4-E2B-it.litertlm",
            parameterCount = "4B (E2B)",
            quantization = "int4 blockwise",
            contextSize = 131072,
            fileSizeBytes = 2_100_000_000L,
            minRamMb = 4096,
            license = "Apache 2.0",
            supportedBackends = listOf("CPU", "GPU", "NPU"),
        ),
        CatalogModel(
            id = "gemma-3n-E2B",
            name = "Gemma 3n E2B",
            family = "Gemma",
            description = "Gemma 3 with NPU-optimized paths. Fast on Qualcomm/MediaTek devices.",
            hfRepo = "google/gemma-3n-E2B-it-litert-lm-preview",
            fileName = "gemma-3n-E2B-it-int4.litertlm",
            parameterCount = "4B (E2B)",
            quantization = "int4 per-channel",
            contextSize = 4096,
            fileSizeBytes = 2_960_000_000L,
            minRamMb = 4096,
            license = "Apache 2.0",
            supportedBackends = listOf("CPU", "GPU", "NPU"),
        ),
        CatalogModel(
            id = "gemma-3n-E4B",
            name = "Gemma 3n E4B",
            family = "Gemma",
            description = "Larger Gemma 3n with NPU acceleration. Best for NPU-equipped devices.",
            hfRepo = "google/gemma-3n-E4B-it-litert-lm-preview",
            fileName = "gemma-3n-E4B-it-int4.litertlm",
            parameterCount = "8B (E4B)",
            quantization = "int4 per-channel",
            contextSize = 4096,
            fileSizeBytes = 4_200_000_000L,
            minRamMb = 6144,
            license = "Apache 2.0",
            supportedBackends = listOf("CPU", "GPU", "NPU"),
        ),
        CatalogModel(
            id = "gemma-3-1B",
            name = "Gemma 3 1B",
            family = "Gemma",
            description = "Ultra-light 1B model. Runs on almost any device with 3GB+ RAM.",
            hfRepo = "litert-community/Gemma3-1B-IT",
            fileName = "Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm",
            parameterCount = "1B",
            quantization = "int4 per-channel",
            contextSize = 4096,
            fileSizeBytes = 557_000_000L,
            minRamMb = 2048,
            license = "Apache 2.0",
            supportedBackends = listOf("CPU", "GPU", "NPU"),
        ),
        CatalogModel(
            id = "phi-4-mini",
            name = "Phi-4-mini",
            family = "Phi",
            description = "Microsoft's 3.8B dense reasoning model. Strong at math and logical tasks.",
            hfRepo = "litert-community/Phi-4-mini-instruct",
            fileName = "Phi-4-mini-instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            parameterCount = "3.8B",
            quantization = "int8 per-channel",
            contextSize = 4096,
            fileSizeBytes = 3_728_000_000L,
            minRamMb = 4096,
            license = "MIT",
        ),
        CatalogModel(
            id = "phi-4-mini-reasoning",
            name = "Phi-4-mini-reasoning",
            family = "Phi",
            description = "Microsoft's 3.8B math model with chain-of-thought reasoning.",
            hfRepo = "litert-community/Phi-4-mini-reasoning",
            fileName = "model.litertlm",
            parameterCount = "3.8B",
            quantization = "int4 blockwise",
            contextSize = 4096,
            fileSizeBytes = 2_600_000_000L,
            minRamMb = 4096,
            license = "MIT",
        ),
        CatalogModel(
            id = "qwen3-0.6B",
            name = "Qwen3 0.6B",
            family = "Qwen",
            description = "Tiny but capable 0.6B model from Alibaba. Good for simple tasks.",
            hfRepo = "litert-community/Qwen3-0.6B",
            fileName = "Qwen3-0.6B.litertlm",
            parameterCount = "0.6B",
            quantization = "int8 dynamic",
            contextSize = 4096,
            fileSizeBytes = 586_000_000L,
            minRamMb = 2048,
            license = "Apache 2.0",
        ),
        CatalogModel(
            id = "qwen2.5-1.5B",
            name = "Qwen2.5 1.5B",
            family = "Qwen",
            description = "Well-rounded 1.5B model. Strong multilingual support.",
            hfRepo = "litert-community/Qwen2.5-1.5B-Instruct",
            fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            parameterCount = "1.5B",
            quantization = "int8 per-channel",
            contextSize = 4096,
            fileSizeBytes = 1_524_000_000L,
            minRamMb = 3072,
            license = "Apache 2.0",
        ),
        CatalogModel(
            id = "smollm3-3B",
            name = "SmolLM3 3B",
            family = "SmolLM",
            description = "HuggingFace's open 3B decoder. Apache-2.0, multilingual, great small reasoner.",
            hfRepo = "litert-community/SmolLM3-3B",
            fileName = "SmolLM3-3B_q4_block32_ekv4096.litertlm",
            parameterCount = "3B",
            quantization = "int4 blockwise",
            contextSize = 4096,
            fileSizeBytes = 1_900_000_000L,
            minRamMb = 3072,
            license = "Apache 2.0",
        ),
        CatalogModel(
            id = "ministral-3-3B",
            name = "Ministral 3B",
            family = "Mistral",
            description = "Mistral AI's 3B instruct model. Efficient and capable.",
            hfRepo = "litert-community/Ministral-3-3B-Instruct-2512",
            fileName = "Ministral-3-3B-Instruct-2512_q4_block32_ekv4096.litertlm",
            parameterCount = "3B",
            quantization = "int4 blockwise",
            contextSize = 4096,
            fileSizeBytes = 2_300_000_000L,
            minRamMb = 4096,
            license = "Apache 2.0",
        ),
        CatalogModel(
            id = "olmo-2-1B",
            name = "OLMo 2 1B",
            family = "OLMo",
            description = "AllenAI's fully-open 1B model (Apache-2.0 weights, data, training code).",
            hfRepo = "litert-community/OLMo-2-1B-Instruct",
            fileName = "OLMo-2-1B-Instruct_q4_block32_ekv4096.litertlm",
            parameterCount = "1B",
            quantization = "int4 blockwise",
            contextSize = 4096,
            fileSizeBytes = 930_000_000L,
            minRamMb = 2048,
            license = "Apache 2.0",
        ),
        CatalogModel(
            id = "minicpm5-1B",
            name = "MiniCPM5 1B",
            family = "MiniCPM",
            description = "OpenBMB's 1B model optimized for on-device deployment. 131K context.",
            hfRepo = "litert-community/MiniCPM5-1B",
            fileName = "minicpm_dynamic_wi8_afp32_gpu_opt.litertlm",
            parameterCount = "1B",
            quantization = "int8 weight-only",
            contextSize = 131072,
            fileSizeBytes = 586_000_000L,
            minRamMb = 2048,
            license = "Apache 2.0",
        ),
        CatalogModel(
            id = "tinyllama-1.1B",
            name = "TinyLlama 1.1B",
            family = "Llama",
            description = "Compact 1.1B Llama model. Fast and widely compatible.",
            hfRepo = "litert-community/TinyLlama-1.1B-Chat-v1.0",
            fileName = "TinyLlama-1.1B-Chat-v1.0_q4_ekv4096.litertlm",
            parameterCount = "1.1B",
            quantization = "int4",
            contextSize = 4096,
            fileSizeBytes = 800_000_000L,
            minRamMb = 2048,
            license = "Apache 2.0",
        ),
        CatalogModel(
            id = "deepseek-r1-7B",
            name = "DeepSeek R1 Distill 7B",
            family = "DeepSeek",
            description = "MIT-licensed reasoning model. Requires 12GB+ RAM. For high-end devices only.",
            hfRepo = "litert-community/DeepSeek-R1-Distill-Qwen-7B",
            fileName = "DeepSeek-R1-Distill-Qwen-7B_q4_block32_ekv4096.litertlm",
            parameterCount = "7B",
            quantization = "int4 blockwise",
            contextSize = 4096,
            fileSizeBytes = 4_200_000_000L,
            minRamMb = 8192,
            license = "MIT",
        ),
        CatalogModel(
            id = "smollm-135M",
            name = "SmolLM 135M",
            family = "SmolLM",
            description = "Tiny 135M model for testing and ultra-low-resource devices.",
            hfRepo = "litert-community/SmolLM-135M-Instruct",
            fileName = "SmolLM-135M-Instruct_q4_ekv4096.litertlm",
            parameterCount = "135M",
            quantization = "int4",
            contextSize = 4096,
            fileSizeBytes = 100_000_000L,
            minRamMb = 1024,
            license = "Apache 2.0",
        ),
    )

    /**
     * The models the app can actually run.
     *
     * Inference goes through llama.cpp ([com.coding.assistant.ai.LlamaEngine]), which reads
     * GGUF only. The `.litertlm` entries in [allModels] are LiteRT-LM format: offering them
     * meant a multi-GB download that ended in "Failed to load model into llama.cpp". They
     * stay in the list for reference but are never shown, searched, or auto-selected. If a
     * LiteRT-LM engine is reintroduced, widen this filter to match the loaded backend.
     */
    val models: List<CatalogModel> =
        allModels.filter { it.fileName.endsWith(".gguf", ignoreCase = true) }

    val families: List<String> = models.map { it.family }.distinct()

    fun byFamily(family: String): List<CatalogModel> = models.filter { it.family == family }

    fun byId(id: String): CatalogModel? = models.find { it.id == id }

    fun search(query: String): List<CatalogModel> {
        val q = query.lowercase()
        return models.filter {
            it.name.lowercase().contains(q) ||
            it.family.lowercase().contains(q) ||
            it.description.lowercase().contains(q)
        }
    }

    val defaultModel: CatalogModel get() = models.first()

    /**
     * The best NPU coding model that fits [deviceRamMb]: prefer the strongest dedicated coder
     * whose minRam fits, falling back to the smaller Qwen coder / instruct. Used by the
     * "Best for coding" one-tap switch — Gemma-E4B is weak at multi-step file/tool coding.
     */
    fun bestCodingModel(deviceRamMb: Int): CatalogModel {
        val coders = listOf("qwen2.5-coder-7b-npu", "qwen3-4b-2507-npu", "qwen2.5-3b-npu")
            .mapNotNull { id -> models.find { it.id == id } }
        return coders.firstOrNull { it.minRamMb <= deviceRamMb } ?: coders.last()
    }
}
