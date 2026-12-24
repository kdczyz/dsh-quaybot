package com.dsh.remote.ui.screens.chat

import com.dsh.remote.gateway.LiveSession
import java.util.Locale

/**
 * 模型列表左侧与当前模型卡片使用的官方品牌图标。
 *
 * [asset] 指向 `assets/model_icons/` 下的原始 SVG 文件。品牌按模型族优先、提供方兜底识别：
 * 例如 `workbuddy/cn:deepseek-v4.1-flash` 会命中 DeepSeek，而不是显示 WorkBuddy 的图标；
 * 未识别的自定义模型返回 null，由界面回退到通用星芒图标。
 */
internal enum class ModelBrand(
    val displayName: String,
    val asset: String,
) {
    CODEX("OpenAI Codex", "codex.svg"),
    OPENAI("OpenAI", "openai.svg"),
    CLAUDE("Claude", "claude.svg"),
    GEMINI("Gemini", "gemini.svg"),
    GEMMA("Gemma", "gemma.svg"),
    GOOGLE("Google AI", "google.svg"),
    DEEPSEEK("DeepSeek", "deepseek.svg"),
    KIMI("Kimi", "kimi.svg"),
    MOONSHOT("Moonshot AI", "moonshot.svg"),
    QWEN("Qwen", "qwen.svg"),
    ALIBABA("Alibaba", "alibaba.svg"),
    DOUBAO("Doubao", "doubao.svg"),
    BYTEDANCE("ByteDance", "bytedance.svg"),
    CHATGLM("ChatGLM", "chatglm.svg"),
    ZHIPU("Zhipu AI", "zhipu.svg"),
    MINIMAX("MiniMax", "minimax.svg"),
    BAIDU("Baidu ERNIE", "baidu.svg"),
    HUNYUAN("Tencent Hunyuan", "hunyuan.svg"),
    SPARK("iFlytek Spark", "spark.svg"),
    IFLYTEK("iFlytek", "iflytek.svg"),
    BAICHUAN("Baichuan", "baichuan.svg"),
    STEPFUN("StepFun", "stepfun.svg"),
    SENSENOVA("SenseNova", "sensenova.svg"),
    YI("Yi", "yi.svg"),
    ZEROONE("01.AI", "zeroone.svg"),
    INTERNLM("InternLM", "internlm.svg"),
    XIAOMI_MIMO("Xiaomi MiMo", "xiaomi_mimo.svg"),
    LONGCAT("LongCat", "longcat.svg"),
    EXAONE("LG EXAONE", "exaone.svg"),
    META("Meta Llama", "meta.svg"),
    MISTRAL("Mistral AI", "mistral.svg"),
    COHERE("Cohere", "cohere.svg"),
    XAI("xAI Grok", "xai.svg"),
    GITHUB_COPILOT("GitHub Copilot", "githubcopilot.svg"),
    MICROSOFT("Microsoft AI", "microsoft.svg"),
    AMAZON("Amazon", "amazon.svg"),
    NVIDIA("NVIDIA", "nvidia.svg"),
    PERPLEXITY("Perplexity", "perplexity.svg"),
    AI21("AI21 Labs", "ai21.svg"),
    AI2("Ai2", "ai2.svg"),
    ALEPH_ALPHA("Aleph Alpha", "alephalpha.svg"),
    REKA("Reka AI", "reka.svg"),
    IBM("IBM", "ibm.svg"),
    ARCEE("Arcee AI", "arcee.svg"),
    LIQUID("Liquid AI", "liquid.svg"),
    TII("TII", "tii.svg"),
    NOUS("Nous Research", "nous.svg"),
    CEREBRAS("Cerebras", "cerebras.svg"),
    SAMBANOVA("SambaNova", "sambanova.svg"),
    OPENROUTER("OpenRouter", "openrouter.svg"),
    GROQ("Groq", "groq.svg"),
    TOGETHER("Together AI", "together.svg"),
    FIREWORKS("Fireworks AI", "fireworks.svg"),
    SILICONCLOUD("SiliconCloud", "siliconcloud.svg"),
    MODELSCOPE("ModelScope", "modelscope.svg"),
    OLLAMA("Ollama", "ollama.svg"),
    LMSTUDIO("LM Studio", "lmstudio.svg"),
    VLLM("vLLM", "vllm.svg"),
    CURSOR("Cursor", "cursor.svg"),
    WINDSURF("Windsurf", "windsurf.svg"),
}

private data class BrandRule(val brand: ModelBrand, val regex: Regex)

private fun rule(brand: ModelBrand, vararg patterns: String): BrandRule =
    BrandRule(brand, Regex(patterns.joinToString("|"), RegexOption.IGNORE_CASE))

/**
 * 顺序即优先级：具体模型族在前，提供方/托管平台在后。
 * 正则均为小写匹配；边界只看字母数字，允许 `-` / `_` / `.` / `/` / `:` 作为模型名分隔符。
 */
private val MODEL_BRAND_RULES: List<BrandRule> = listOf(
    rule(ModelBrand.CODEX, "codex"),
    rule(
        ModelBrand.OPENAI,
        "openai",
        "chatgpt",
        "gpt",
        "(?<![a-z0-9])o[1-9](?![0-9])",
        "(?<![a-z0-9])(?:dall[-_ ]?e|sora|whisper)(?![a-z0-9])",
    ),
    rule(
        ModelBrand.CLAUDE,
        "anthropic",
        "claude",
        "(?<![a-z0-9])(?:sonnet|opus|haiku)(?![a-z0-9])",
    ),
    rule(ModelBrand.GEMINI, "gemini"),
    rule(ModelBrand.GEMMA, "gemma"),
    rule(
        ModelBrand.GOOGLE,
        "google",
        "deepmind",
        "vertex",
        "(?<![a-z0-9])(?:palm|bard|imagen|veo|learnlm)(?![a-z0-9])",
    ),
    rule(ModelBrand.DEEPSEEK, "deepseek", "深度求索"),
    rule(ModelBrand.KIMI, "kimi", "月之暗面"),
    rule(ModelBrand.MOONSHOT, "moonshot"),
    rule(ModelBrand.QWEN, "qwen", "qwq", "qvq", "tongyi", "通义", "千问"),
    rule(ModelBrand.ALIBABA, "alibaba", "阿里"),
    rule(ModelBrand.DOUBAO, "doubao", "豆包", "seed[-_ ]?(?:oss|\\d)", "byteplus"),
    rule(ModelBrand.BYTEDANCE, "bytedance", "volcengine", "火山"),
    rule(ModelBrand.CHATGLM, "chatglm"),
    rule(ModelBrand.ZHIPU, "zhipu", "智谱", "codegeex", "(?<![a-z0-9])glm(?:[-_.]|\\d|$)"),
    rule(ModelBrand.MINIMAX, "minimax", "abab", "hailuo", "海螺"),
    rule(ModelBrand.BAIDU, "baidu", "ernie", "文心", "yiyan", "wenxin"),
    rule(ModelBrand.HUNYUAN, "hunyuan", "混元", "tencent", "腾讯"),
    rule(
        ModelBrand.SPARK,
        "(?<![a-z0-9])spark(?:[-_.]|\\d|$)",
        "星火",
    ),
    rule(ModelBrand.IFLYTEK, "讯飞", "iflytek"),
    rule(ModelBrand.BAICHUAN, "baichuan", "百川"),
    rule(
        ModelBrand.STEPFUN,
        "stepfun",
        "阶跃",
        "(?<![a-z0-9])step(?:[-_.]|fun|\\d|$)",
    ),
    rule(ModelBrand.SENSENOVA, "sensenova", "sensetime", "商汤", "日日新"),
    rule(ModelBrand.YI, "(?<![a-z0-9])yi(?:[-_.]|\\d|$)"),
    rule(ModelBrand.ZEROONE, "01[-_ ]?ai", "zeroone", "零一万物", "lingyi"),
    rule(ModelBrand.INTERNLM, "internlm", "书生", "浦语"),
    rule(ModelBrand.XIAOMI_MIMO, "xiaomi", "小米", "(?<![a-z0-9])mimo(?:[-_.]|\\d|$)"),
    rule(ModelBrand.LONGCAT, "longcat", "美团"),
    rule(ModelBrand.EXAONE, "exaone", "lg[-_ ]?ai"),
    rule(
        ModelBrand.META,
        "llama",
        "codellama",
        "purplellama",
        "(?<![a-z0-9])meta(?![a-z0-9])",
    ),
    rule(
        ModelBrand.MISTRAL,
        "mistral",
        "mixtral",
        "codestral",
        "pixtral",
        "magistral",
        "devstral",
        "ministral",
        "voxtral",
    ),
    rule(ModelBrand.COHERE, "cohere", "command[-_ ]?(?:r|a|light|nightly|plus)"),
    rule(ModelBrand.XAI, "grok", "xai", "x-ai"),
    rule(ModelBrand.GITHUB_COPILOT, "github[-_ ]?copilot"),
    rule(
        ModelBrand.MICROSOFT,
        "microsoft",
        "(?<![a-z0-9])phi(?:[-_.]|\\d|$)",
        "(?<![a-z0-9])copilot(?![a-z0-9])",
    ),
    rule(
        ModelBrand.AMAZON,
        "amazon",
        "bedrock",
        "(?<![a-z0-9])nova(?:[-_.]|\\d|$)",
        "(?<![a-z0-9])titan(?:[-_.]|\\d|$)",
    ),
    rule(ModelBrand.NVIDIA, "nvidia", "nemotron"),
    rule(ModelBrand.PERPLEXITY, "perplexity", "(?<![a-z0-9])sonar(?:[-_.]|\\d|$)"),
    rule(ModelBrand.AI21, "ai21", "jamba"),
    rule(ModelBrand.AI2, "ai2", "allenai", "olmo", "molmo"),
    rule(ModelBrand.ALEPH_ALPHA, "alephalpha", "aleph[-_ ]alpha", "luminous"),
    rule(ModelBrand.REKA, "reka"),
    rule(ModelBrand.IBM, "(?<![a-z0-9])ibm(?![a-z0-9])", "granite"),
    rule(ModelBrand.ARCEE, "arcee"),
    rule(ModelBrand.LIQUID, "liquid", "(?<![a-z0-9])lfm(?:[-_.]|\\d|$)"),
    rule(ModelBrand.TII, "(?<![a-z0-9])tii(?![a-z0-9])", "falcon"),
    rule(ModelBrand.NOUS, "nous", "hermes"),
    rule(ModelBrand.CEREBRAS, "cerebras"),
    rule(ModelBrand.SAMBANOVA, "sambanova"),
    rule(ModelBrand.OPENROUTER, "openrouter"),
    rule(ModelBrand.GROQ, "groq"),
    rule(ModelBrand.TOGETHER, "together"),
    rule(ModelBrand.FIREWORKS, "fireworks"),
    rule(ModelBrand.SILICONCLOUD, "siliconcloud", "siliconflow", "硅基流动"),
    rule(ModelBrand.MODELSCOPE, "modelscope", "魔搭"),
    rule(ModelBrand.OLLAMA, "ollama"),
    rule(ModelBrand.LMSTUDIO, "lmstudio", "lm studio"),
    rule(ModelBrand.VLLM, "vllm"),
    rule(ModelBrand.GITHUB_COPILOT, "github"),
    rule(ModelBrand.CURSOR, "cursor"),
    rule(ModelBrand.WINDSURF, "windsurf", "codeium"),
)

/**
 * 从模型目录条目自动识别品牌。
 *
 * 同时检查提供方与模型信息，但模型族规则优先，因此网关/聚合平台前缀不会压过真实模型品牌。
 */
internal fun detectModelBrand(
    provider: String,
    providerName: String,
    modelId: String,
    modelName: String,
): ModelBrand? {
    val haystack = buildString {
        append(providerName)
        append(' ')
        append(modelName)
        append(' ')
        append(provider)
        append(' ')
        append(modelId)
    }.lowercase(Locale.ROOT)
    if (haystack.isBlank()) return null
    return MODEL_BRAND_RULES.firstOrNull { it.regex.containsMatchIn(haystack) }?.brand
}

/** 只有展示名时（底栏选中模型、快捷切换行）的识别入口。 */
internal fun detectModelBrandFromText(text: String): ModelBrand? =
    detectModelBrand(provider = "", providerName = "", modelId = "", modelName = text)

internal fun LiveSession.ModelOption.modelBrandOrNull(): ModelBrand? =
    detectModelBrand(
        provider = provider,
        providerName = providerName,
        modelId = modelId,
        modelName = modelName,
    )

internal fun LiveSession.ModelSelection.modelBrandOrNull(): ModelBrand? =
    detectModelBrand(
        provider = provider,
        providerName = "",
        modelId = model,
        modelName = modelName,
    )
