package io.github.dshfolk.desktoppet

import me.bmax.apatch.dsh.ext.DshExtensionHost

/**
 * 桌宠的名字。
 *
 * ## 为什么是「轮换」而不是输入框
 *
 * 动作条是贴在桌宠下方的一行按钮，尺寸只有几百 dp；在它旁边弹一个 TextField 会
 * 抢走输入焦点，把桌宠挤到键盘上面 —— 而用户点「改名」时通常只是想让称呼换个口味，
 * 不是要写一段长文。所以这里做成**在候选之间轮换**：点一下换下一个，看到喜欢的就停手。
 *
 * 想精确控制名字的用户可以在配置面板那条路上改（那里有输入框）。
 *
 * ## 名字存哪
 *
 * 存 prefs（`host.fs.prefs("pet")`），与其它配置同一处。**不放进词库文件**：
 * 词库是"台词池"，名字是"这只宠物的身份"，混在一起的话用户重新导入词库会把
 * 自己起的名字冲掉。
 */
object PetNameHolder {

    /** 候选名字。第一项是默认值。 */
    val CANDIDATES: List<String> = listOf("桌宠", "小桌", "阿桌", "静静", "阿洛", "小依")

    private const val KEY_NAME = "pet_name"

    private fun prefs(host: DshExtensionHost) =
        runCatching { host.fs.prefs("pet") }.getOrNull()

    /** 当前名字；没设过就是候选里的第一个。 */
    fun current(host: DshExtensionHost): String {
        val stored = prefs(host)?.getString(KEY_NAME, null)
        return stored?.takeIf { it.isNotBlank() } ?: CANDIDATES.first()
    }

    /**
     * 换到下一个候选名，返回新名字。
     *
     * 存的是**名字本身**而不是下标：候选表将来增删时，存下标会让用户的名字
     * 莫名其妙跳到另一个（甚至越界取不到）。存名字最坏是候选表里没了它 ——
     * 那时 current() 退回第一个，行为可预测。
     */
    fun cycle(host: DshExtensionHost): String {
        val cur = current(host)
        val idx = CANDIDATES.indexOf(cur)
        // 当前名字不在候选表里（用户从配置面板起的名）：从第一个开始，而不是报错。
        val next = if (idx < 0) CANDIDATES.first() else CANDIDATES[(idx + 1) % CANDIDATES.size]
        prefs(host)?.edit()?.putString(KEY_NAME, next)?.apply()
        return next
    }

    /** 显式设置（配置面板用）。 */
    fun set(host: DshExtensionHost, name: String) {
        val v = name.trim()
        val e = prefs(host)?.edit() ?: return
        if (v.isEmpty()) e.remove(KEY_NAME) else e.putString(KEY_NAME, v)
        e.apply()
    }
}
