package com.dsh.remote.ui.screens.chat

import com.dsh.remote.gateway.LiveSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelBrandDetectorTest {

    private fun detect(
        provider: String = "",
        providerName: String = "",
        modelId: String = "",
        modelName: String = "",
    ): ModelBrand? = detectModelBrand(provider, providerName, modelId, modelName)

    @Test
    fun `screenshot catalog models resolve to their model vendors`() {
        assertEquals(
            ModelBrand.EXAONE,
            detect("custom", "自定义", "exaone/k-k-exaone_v2.5", "exaone/k-k-exaone_v2.5"),
        )
        assertEquals(
            ModelBrand.DEEPSEEK,
            detect("custom", "自定义", "lightvela/deepseek-v4-pro-202606", "lightvela/deepseek-v4-pro-202606"),
        )
        assertEquals(
            ModelBrand.QWEN,
            detect("custom", "自定义", "meoo/qwen3.7-max", "meoo/qwen3.7-max"),
        )
        assertEquals(
            ModelBrand.DEEPSEEK,
            detect(
                "custom",
                "自定义",
                "workbuddy/cn:deepseek-v4.1-flash",
                "服务器默认",
            ),
        )
        assertNull(detect("custom", "自定义", "lightvela/auto", "服务器默认"))
    }

    @Test
    fun `major frontier model families are recognized`() {
        assertEquals(ModelBrand.OPENAI, detect("openai", "OpenAI", "gpt-5", "GPT-5"))
        assertEquals(ModelBrand.OPENAI, detect("azure", "Azure", "o3-mini", "o3 mini"))
        assertEquals(ModelBrand.CODEX, detect("openai", "OpenAI", "gpt-5-codex", "GPT-5 Codex"))
        assertEquals(ModelBrand.CLAUDE, detect("anthropic", "Anthropic", "claude-sonnet-4.5", "Claude Sonnet 4.5"))
        assertEquals(ModelBrand.GEMINI, detect("google", "Google", "gemini-2.5-pro", "Gemini 2.5 Pro"))
        assertEquals(ModelBrand.GEMMA, detect("google", "Google", "gemma-3-27b", "Gemma 3"))
        assertEquals(ModelBrand.DEEPSEEK, detect("deepseek", "DeepSeek", "deepseek-v3.1", "DeepSeek V3.1"))
        assertEquals(ModelBrand.KIMI, detect("moonshot", "Moonshot", "kimi-k2-instruct", "Kimi K2"))
        assertEquals(ModelBrand.MOONSHOT, detect("moonshot", "Moonshot", "moonshot-v1-128k", "Moonshot V1"))
        assertEquals(ModelBrand.QWEN, detect("alibaba", "Alibaba", "qwen3-max", "Qwen3 Max"))
        assertEquals(ModelBrand.DOUBAO, detect("bytedance", "ByteDance", "doubao-seed-1.6", "Doubao Seed"))
        assertEquals(ModelBrand.ZHIPU, detect("zhipu", "智谱", "glm-4.5", "GLM-4.5"))
        assertEquals(ModelBrand.CHATGLM, detect("zhipu", "智谱", "chatglm3-6b", "ChatGLM3"))
        assertEquals(ModelBrand.MINIMAX, detect("minimax", "MiniMax", "minimax-m2", "MiniMax M2"))
        assertEquals(ModelBrand.BAIDU, detect("baidu", "Baidu", "ernie-4.5-21b", "文心 4.5"))
        assertEquals(ModelBrand.HUNYUAN, detect("tencent", "Tencent", "hunyuan-turbos", "混元 Turbo S"))
        assertEquals(ModelBrand.SPARK, detect("iflytek", "iFlytek", "spark-x1", "讯飞星火 X1"))
        assertEquals(ModelBrand.YI, detect("01-ai", "01.AI", "yi-lightning", "Yi Lightning"))
        assertEquals(ModelBrand.XAI, detect("xai", "xAI", "grok-4", "Grok 4"))
    }

    @Test
    fun `international and domestic vendors are recognized`() {
        assertEquals(ModelBrand.META, detect("meta", "Meta", "meta-llama-3.1-405b", "Llama 3.1"))
        assertEquals(ModelBrand.MISTRAL, detect("mistral", "Mistral", "mistral-large", "Mistral Large"))
        assertEquals(ModelBrand.COHERE, detect("cohere", "Cohere", "command-r-plus", "Command R+"))
        assertEquals(ModelBrand.MICROSOFT, detect("microsoft", "Microsoft", "phi-4", "Phi-4"))
        assertEquals(ModelBrand.AMAZON, detect("amazon", "Amazon", "nova-pro", "Amazon Nova Pro"))
        assertEquals(ModelBrand.NVIDIA, detect("nvidia", "NVIDIA", "nemotron-4", "Nemotron 4"))
        assertEquals(ModelBrand.PERPLEXITY, detect("perplexity", "Perplexity", "sonar-pro", "Sonar Pro"))
        assertEquals(ModelBrand.AI21, detect("ai21", "AI21", "jamba-1.5", "Jamba 1.5"))
        assertEquals(ModelBrand.AI2, detect("ai2", "Ai2", "olmo-2", "OLMo 2"))
        assertEquals(ModelBrand.IBM, detect("ibm", "IBM", "granite-3.1", "Granite 3.1"))
        assertEquals(ModelBrand.BAICHUAN, detect("baichuan", "百川", "baichuan4", "百川 4"))
        assertEquals(ModelBrand.STEPFUN, detect("stepfun", "阶跃星辰", "step-2", "Step 2"))
        assertEquals(ModelBrand.SENSENOVA, detect("sensetime", "商汤", "sensenova-5", "SenseNova 5"))
        assertEquals(ModelBrand.INTERNLM, detect("shanghai-ai-lab", "书生", "internlm2.5", "InternLM 2.5"))
        assertEquals(ModelBrand.XIAOMI_MIMO, detect("xiaomi", "小米", "mimo-7b", "MiMo"))
        assertEquals(ModelBrand.LONGCAT, detect("meituan", "美团", "longcat-flash", "LongCat"))
    }

    @Test
    fun `model family wins over gateway or hosting provider`() {
        assertEquals(
            ModelBrand.CLAUDE,
            detect("openrouter", "OpenRouter", "anthropic/claude-3.7-sonnet", "Claude 3.7 Sonnet"),
        )
        assertEquals(
            ModelBrand.OPENAI,
            detect("openrouter", "OpenRouter", "openai/gpt-5", "GPT-5"),
        )
        assertEquals(
            ModelBrand.DEEPSEEK,
            detect("siliconcloud", "SiliconCloud", "deepseek-ai/DeepSeek-V3", "DeepSeek V3"),
        )
        assertEquals(
            ModelBrand.OPENROUTER,
            detect("openrouter", "OpenRouter", "stealth/auto", "Auto"),
        )
        assertEquals(
            ModelBrand.GROQ,
            detect("groq", "Groq", "custom-model", "Custom Model"),
        )
    }

    @Test
    fun `catalog extension helpers are nullable and inspect all fields`() {
        assertNull(
            LiveSession.ModelOption(
                provider = "custom",
                providerName = "自定义",
                modelId = "lightvela/auto",
                modelName = "服务器默认",
            ).modelBrandOrNull(),
        )
        assertEquals(
            ModelBrand.DEEPSEEK,
            LiveSession.ModelSelection(
                provider = "custom",
                model = "deepseek-v4.1-flash",
                modelName = "DeepSeek V4.1 Flash",
            ).modelBrandOrNull(),
        )
        assertEquals(ModelBrand.KIMI, detectModelBrandFromText("Kimi K2 Thinking"))
        assertNull(detectModelBrandFromText("选择模型"))
    }
}
