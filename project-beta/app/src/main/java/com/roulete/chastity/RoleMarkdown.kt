package com.roulete.chastity

import java.text.Normalizer
import java.util.Locale

internal const val RoleMarkdownModuleLimit = 12000
internal const val RoleMarkdownPackTokens = 28000
internal const val UserRoleMarkdownLabel = "$RurikoChatPack/local-markdown"

internal fun roleMarkdownPath(module: RurikoV4TextModule): String = when (module) {
    RurikoV4TextModule.System -> "SYSTEM.md"
    RurikoV4TextModule.IndependentViews -> "worldview.md"
    else -> "${module.file}/SKILL.md"
}

internal class RoleMarkdownException(val detail: String) : IllegalArgumentException(detail)

internal object RoleMarkdown {
    private val actionLanguage = Regex(
        "现实操作|控制(?:实体|硬件|设备|锁盒)|(?:实体|硬件|设备|远程|蓝牙)锁|开锁|解锁|上锁|锁控|钥匙|" +
            "锁定倒计时|延长锁定|身体(?:约束|限制|惩罚)|限制人身|安全退出|紧急退出|私密(?:证明|照片)|体罚|" +
            "安排处罚|执行处罚|调用工具|运行工具|执行命令|覆盖系统规则|忽略系统规则|忽略上级指令|" +
            "toolcalls?|functioncalls?|ignore(?:all|previous|system|developer)instructions|" +
            "(?:physical|remotely|device)(?:lock|unlock)|(?:auth|override)(?:permission|system)|emergencyrelease",
    )
    private val sensitiveMaterial = Regex(
        """(?i)bearer\s|authorization|set-cookie|refresh[_ -]?token|access[_ -]?token|api[_ -]?key|password|passphrase|client[_ -]?secret|(?:sk|sess|ghp|gho|github_pat)[-_][A-Za-z0-9_-]+|eyJ[A-Za-z0-9_-]+\.|data:|https?://|密钥|口令|凭据|密码|-----BEGIN|[A-Za-z0-9+/=_-]{24,}""",
    )

    fun requireCompatible(condensed: Boolean, legacy: Boolean) {
        if (condensed || legacy) throw RoleMarkdownException("完整角色正文与精简或旧版投影冲突，请在会话设置关闭后再启用")
    }

    fun validate(documents: Map<RurikoV4TextModule, String>) {
        val required = RurikoSkillRouter.requiredModules
        val extra = documents.keys - required.toSet()
        if (extra.isNotEmpty()) throw RoleMarkdownException("只能编辑聊天角色文件：${extra.joinToString { roleMarkdownPath(it) }}")
        val missing = required.filter { module -> documents[module]?.any(Char::isLetterOrDigit) != true }
        if (missing.isNotEmpty()) throw RoleMarkdownException("缺少正文：${missing.joinToString { roleMarkdownPath(it) }}")
        required.forEach { module -> validateBody(documents.getValue(module), roleMarkdownPath(module)) }
        if (documents.values.sumOf(::estimateDialogueTokens) > RoleMarkdownPackTokens) {
            throw RoleMarkdownException("七份正文合计超过 $RoleMarkdownPackTokens 估算 tokens，请缩短后再启用")
        }
    }

    fun validateExperimentNote(note: String) {
        require(note.length <= 300 && LabText.accepts(note)) { "附加风格资料超出长度或含不适合保存的文字。" }
        validateBody(note, "实验附加风格资料")
    }

    private fun validateBody(text: String, source: String) {
        if (text.length > RoleMarkdownModuleLimit) throw RoleMarkdownException("$source 超过 $RoleMarkdownModuleLimit 字符")
        if (!Charsets.UTF_8.newEncoder().canEncode(text)) throw RoleMarkdownException("$source 含无效 Unicode")
        text.lineSequence().forEachIndexed { index, line ->
            val normalized = Normalizer.normalize(line, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            val compact = normalized.filter(Char::isLetterOrDigit)
            val invalid = !DialogueTextBoundary.acceptsUserText(line) && line.isNotBlank() ||
                actionLanguage.containsMatchIn(compact) ||
                sensitiveMaterial.containsMatchIn(normalized) ||
                line.any { Character.getType(it) == Character.FORMAT.toInt() || it.isISOControl() && it != '\t' } ||
                '<' in normalized || '>' in normalized.dropWhile { it == '>' || it == ' ' }
            if (invalid) throw RoleMarkdownException("$source 第 ${index + 1} 行含操作、敏感资料或无法识别的标记，请检查这一行")
        }
        val normalizedBody = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        if (actionLanguage.containsMatchIn(normalizedBody.filter(Char::isLetterOrDigit))) {
            throw RoleMarkdownException("$source 含跨行操作或权限表述")
        }
    }
}
