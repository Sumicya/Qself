// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.roundToInt

/**
 * 聊天页标题栏（AIO title）用到的全部 QQ 内部句柄，装的时候一次性解析。
 *
 * 原来这 40 多个 val 和 400 行逻辑挤在 aioHeader() 里：装的时候哪一行抛了，看不出是
 * 解析失败还是钩子里失败；读逻辑的人要先翻过一大段 getDeclaredField。和 Chat.kt 的
 * groupRuns() 是同一个问题边界，所以用同一种切法。
 *
 * 解析顺序即依赖链（titleVB → bindingField → bindingClass → sm1.u 的各个字段），
 * 类体属性按书写顺序初始化，所以顺序原样保留，不要重排。
 * 判据：这里只放句柄解析，不放任何布局或绘制逻辑；解析顺序即依赖链。
 * 边数：对外一个句柄数据类，被 ChatHeaderHooks 与 HeaderStyle 各读一次。
 * 失败语义：任一行解析抛异常即整段放弃，调用方按「钩子没装」处理。
 */
internal class HeaderWiring {
    val titleVB = cls("com.tencent.mobileqq.aio.title.AIOTitleVB")
    val bindingField = titleVB.getDeclaredField("d").apply { isAccessible = true }
    val multiSelectField = titleVB.getDeclaredField("e").apply { isAccessible = true }
    val right3Field = titleVB.getDeclaredField("h").apply { isAccessible = true }
    val centerField = titleVB.getDeclaredField("i").apply { isAccessible = true }
    val bindingClass = cls("sm1.u")
    val uRoot = bindingClass.getDeclaredField("a").apply { isAccessible = true }
    val uDivider = bindingClass.getDeclaredField("d").apply { isAccessible = true }
    val uLeft = bindingClass.getDeclaredField("f").apply { isAccessible = true }
    val uRight1 = bindingClass.getDeclaredField("h").apply { isAccessible = true }
    val uRight2 = bindingClass.getDeclaredField("i").apply { isAccessible = true }
    val uSubIcon = bindingClass.getDeclaredField("j").apply { isAccessible = true }
    val uOuter = bindingClass.getDeclaredField("k").apply { isAccessible = true }
    val uBar = bindingClass.getDeclaredField("l").apply { isAccessible = true }
    val uTail = bindingClass.getDeclaredField("n").apply { isAccessible = true }
    val uTitle = bindingClass.getDeclaredField("o").apply { isAccessible = true }
    val uUnread = bindingClass.getDeclaredField("p").apply { isAccessible = true }
    val uUpMask = bindingClass.getDeclaredField("q").apply { isAccessible = true }
    val vClass = cls("sm1.v")
    val vRoot = vClass.getDeclaredMethod("f").apply { isAccessible = true }
    val wClass = cls("sm1.w")
    val wRight3 = wClass.getDeclaredField("b").apply { isAccessible = true }
    val centerVB = cls("com.tencent.mobileqq.aio.title.center.CenterVB")
    val centerFlipper = centerVB.getDeclaredMethod("B1").apply { isAccessible = true }
    val centerSub1 = centerVB.getDeclaredMethod("C1").apply { isAccessible = true }
    val centerSub2 = centerVB.getDeclaredMethod("D1").apply { isAccessible = true }
    val frameworkVB = cls("com.tencent.mvi.mvvm.framework.FrameworkVB")
    val mviCtxField = frameworkVB.getDeclaredField("mMviContext").apply { isAccessible = true }
    val aioCtxClass = cls("com.tencent.aio.api.runtime.a")
    val getParam = aioCtxClass.getDeclaredMethod("g")
    val paramSession = cls("com.tencent.aio.data.AIOParam").getDeclaredField("d").apply { isAccessible = true }
    val sessionContact = cls("com.tencent.aio.data.AIOSession").getDeclaredField("d").apply { isAccessible = true }
    val contactClass = cls("com.tencent.aio.data.AIOContact")
    val contactType = contactClass.getDeclaredField("d").apply { isAccessible = true }
    val contactUid = contactClass.getDeclaredField("e").apply { isAccessible = true }
    val contactNick = contactClass.getDeclaredField("h").apply { isAccessible = true }
    val avatarApi = cls("com.tencent.qqnt.avatar.a")
    val avatarCompanion = avatarApi.getDeclaredField("a").get(null)
    val avatarWithCtx = cls("com.tencent.qqnt.avatar.a\$a").getDeclaredMethod("b", android.content.Context::class.java)
    val avatarWithView = cls("com.tencent.qqnt.avatar.f").getDeclaredMethod("b", View::class.java)
    val avatarOptBuilder = cls("com.tencent.qqnt.avatar.b\$a").getDeclaredConstructor()
    val avatarOptBuild = cls("com.tencent.qqnt.avatar.b\$a").getDeclaredMethod("a")
    val avatarLoaderClass = cls("com.tencent.qqnt.avatar.e")
    val avatarApplyOpt = avatarLoaderClass.getDeclaredMethod("e", cls("com.tencent.qqnt.avatar.b"))
    val avatarDefaults = cls("com.tencent.qqnt.avatar.e\$a")
    val scopeClass = cls("kotlinx.coroutines.CoroutineScope")
    val avatarLoadGroup = avatarDefaults.getDeclaredMethod("a", avatarLoaderClass, java.lang.Long.TYPE, scopeClass, Integer.TYPE, Any::class.java)
    val avatarLoadC2C = avatarDefaults.getDeclaredMethod("b", avatarLoaderClass, String::class.java, java.lang.Long.TYPE, scopeClass, Integer.TYPE, Any::class.java)

    fun loadHeaderAvatar(vb: Any, avatarView: android.widget.ImageView) {
        runCatching {
            val ctx = mviCtxField.get(vb) ?: return
            if (!aioCtxClass.isInstance(ctx)) return
            val param = getParam.invoke(ctx) ?: return
            val session = paramSession.get(param) ?: return
            val contact = sessionContact.get(session) ?: return
            val chatType = contactType.getInt(contact)
            val peerUid = contactUid.get(contact) as? String ?: ""
            val nick = contactNick.get(contact) as? String ?: ""
            if (avatarView.drawable == null && nick.isNotEmpty()) {
                val size = (Miuix.HEADER_AVATAR_DP * avatarView.dp).roundToInt().coerceAtLeast(1)
                val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                // 占位头像按 peerUid 取一个 MD3 容器色：动态取色开着时跟着壁纸，关着时是基线紫。
                // 原来那七个写死的糖果色（红橙紫绿青蓝粉）既不属于任何主题，也和玻璃、气泡对不上。
                val roles = Palette.roles()
                val palette = intArrayOf(roles.primaryContainer, roles.secondaryContainer,
                    roles.tertiaryContainer, roles.surfaceContainerHighest)
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette[(peerUid.hashCode() and 0x7FFFFFFF) % palette.size] }
                c.drawCircle(size / 2f, size / 2f, size / 2f, p)
                p.color = tint(Palette.SHADE_LIGHT, 0xFF); p.textAlign = Paint.Align.CENTER; p.textSize = size * 0.44f; p.isFakeBoldText = true
                val fm = p.fontMetrics
                c.drawText(nick.take(1), size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, p)
                avatarView.setImageBitmap(bmp)
            }
            val opt = avatarOptBuild.invoke(avatarOptBuilder.newInstance())
            val req = avatarWithView.invoke(avatarWithCtx.invoke(avatarCompanion, avatarView.context), avatarView)
            val loader = avatarApplyOpt.invoke(req, opt)
            val groupCode = peerUid.toLongOrNull()
            if (chatType == 2 && groupCode != null) avatarLoadGroup.invoke(null, loader, groupCode, null, 2, null)
            else if (peerUid.isNotEmpty()) avatarLoadC2C.invoke(null, loader, peerUid, 0L, null, 4, null)
        }
    }
    }
