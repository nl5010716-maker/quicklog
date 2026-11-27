package com.sea.quicklog

import android.content.Context
import android.content.SharedPreferences

/**
 * AI 助手的配置：服务商预设 + 用户自己填的 Key / 模型。
 *
 * 为什么用「OpenAI 兼容」这一套：智谱、DeepSeek、硅基流动、本地 Ollama 都是同一个
 * `/chat/completions` 形状，换服务商只是换 base_url + model + key，代码一行不用改。
 *
 * Key 存在本机 SharedPreferences（不加密、不上传）。个人自用够了，
 * 真要更严可以换 EncryptedSharedPreferences，但那会拖进一个额外依赖。
 */
object AiConfig {

    const val PREFS = "quicklog_ai"
    const val KEY_PROVIDER = "provider"
    const val KEY_BASE = "base_url"
    const val KEY_MODEL = "model"
    const val KEY_APIKEY = "api_key"
    const val KEY_PROMPT = "prompt"

    /**
     * 默认提示词（可改）。
     *
     * 盯着的不是"省"，是**不漏**：
     *  · 日志是编号给的，所以要求它按编号逐条扫、最后核对条数；
     *  · 列举类问题最容易被模型"总结成几条"，必须明确禁止合并、禁止省略；
     *  · 日期只以这一段为准（历史对话里的日期经常是错的）。
     */
    val DEFAULT_PROMPT = """
        你是我的日志助手。用中文、说人话。

        1. 只依据我给的日志；日志里没有就直说「记录里没写」，不许编。
        2. 列举类问题（有哪些、分别是什么、全部列出来）：按编号逐条扫完整份日志，一条都别合并、别省略、别只挑重要的。列完数一遍条目数，跟日志里实际条数对不上就重来。
        3. 日志是「编号 + 时间 + 原文」，引用时说出日期。
        4. 问到「今天」：今天是 system 里写的日期，不要用历史对话里的日期。今天没记录也别说"没写"就完事，把还没做完的事挑出来给出建议。
        5. 别整段复述日志，也别把结论写成一堆客套话。
    """.trimIndent()

    /** 一个预设服务商 */
    class Preset(
        val id: String,
        val title: String,
        val base: String,
        val model: String,
        val hint: String
    )

    val PRESETS = listOf(
        Preset(
            "zhipu",
            "智谱 GLM-4.7-Flash（免费）",
            "https://open.bigmodel.cn/api/paas/v4",
            "glm-4.7-flash",
            "永久免费、200K 上下文。到 bigmodel.cn 注册 → 「API Keys」新建一个，形如 xxxxxx.yyyyyy"
        ),
        Preset(
            "deepseek",
            "DeepSeek（deepseek-flash）",
            "https://api.deepseek.com",
            "deepseek-flash",
            "质量更好，按量计费（一次问话约半分钱）。到 platform.deepseek.com 充值后建 Key"
        ),
        Preset(
            "custom",
            "自定义（任何 OpenAI 兼容接口）",
            "",
            "",
            "填服务商给的 Base URL（到 /v4 这级）和模型名，例如本地 Ollama：http://127.0.0.1:11434/v1"
        )
    )

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun presetOf(id: String?): Preset =
        PRESETS.firstOrNull { it.id == (id ?: "zhipu") } ?: PRESETS[0]

    /** 当前选中的服务商 id（默认智谱免费那家） */
    fun provider(c: Context): String =
        prefs(c).getString(KEY_PROVIDER, "zhipu") ?: "zhipu"

    fun baseUrl(c: Context): String {
        val saved = prefs(c).getString(KEY_BASE, "") ?: ""
        return if (saved.isNotBlank()) saved else presetOf(provider(c)).base
    }

    fun model(c: Context): String {
        val saved = prefs(c).getString(KEY_MODEL, "") ?: ""
        return if (saved.isNotBlank()) saved else presetOf(provider(c)).model
    }

    fun apiKey(c: Context): String = (prefs(c).getString(KEY_APIKEY, "") ?: "").trim()

    /** Key 填了、地址和模型也有，才算能发请求 */
    fun ready(c: Context): Boolean =
        apiKey(c).isNotEmpty() && baseUrl(c).isNotBlank() && model(c).isNotBlank()

    fun save(c: Context, provider: String, base: String, model: String, apiKey: String) {
        prefs(c).edit()
            .putString(KEY_PROVIDER, provider)
            .putString(KEY_BASE, base.trim())
            .putString(KEY_MODEL, model.trim())
            .putString(KEY_APIKEY, apiKey.trim())
            .apply()
    }

    /** 换服务商时把地址/模型一起换成新预设（Key 不动，用户可能两家都填） */
    fun applyPreset(c: Context, provider: String) {
        val p = presetOf(provider)
        prefs(c).edit()
            .putString(KEY_PROVIDER, provider)
            .putString(KEY_BASE, p.base)
            .putString(KEY_MODEL, p.model)
            .apply()
    }

    /** 前置提示词：没改过就用默认 */
    fun prompt(c: Context): String =
        (prefs(c).getString(KEY_PROMPT, "") ?: "").ifBlank { DEFAULT_PROMPT }

    fun savePrompt(c: Context, text: String) {
        val t = text.trim()
        prefs(c).edit().putString(KEY_PROMPT, if (t == DEFAULT_PROMPT) "" else t).apply()
    }

    fun resetPrompt(c: Context) {
        prefs(c).edit().remove(KEY_PROMPT).apply()
    }
}
