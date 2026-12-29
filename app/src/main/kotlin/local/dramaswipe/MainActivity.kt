package local.dramaswipe

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val ink = Color.rgb(242,247,246)
    private val sub = Color.rgb(177,187,193)
    private val mint = Color.rgb(148,234,200)
    private val bg = Color.rgb(16,19,23)
    private val panel = Color.rgb(28,33,39)
    private val prefs by lazy { settings }
    private lateinit var heading: TextView
    private lateinit var subtitle: TextView
    private lateinit var action: Button
    private lateinit var service: TextView
    private lateinit var counter: TextView
    private lateinit var recent: TextView
    private lateinit var vision: Switch
    private fun dp(v: Int) = (v*resources.displayMetrics.density+.5f).toInt()
    private fun rounded(color: Int, r: Int = 20) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private fun LinearLayout.place(v: View, top: Int = 0, weight: Float = 0f, width: Int = -1) {
        addView(v, LinearLayout.LayoutParams(width,ViewGroup.LayoutParams.WRAP_CONTENT,weight).apply {
            topMargin = dp(top)
        })
    }

    private fun LinearLayout.label(value: String, size: Int, color: Int = ink,
        bold: Boolean = false, top: Int = 0, weight: Float = 0f): TextView {
        val v = TextView(this@MainActivity).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            setLineSpacing(dp(3).toFloat(),1f)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        place(v,top, weight, if (weight>0) 0 else if (orientation==LinearLayout.HORIZONTAL) -2 else -1)
        return v
    }

    private fun LinearLayout.section(gap: Int = 0, pad: Int = 0, color: Int? = null, row: Boolean = false): LinearLayout {
        val layout = LinearLayout(this@MainActivity).apply {
            orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            if (color != null) background = rounded(color)
            setPadding(dp(pad),dp(pad),dp(pad),dp(pad))
        }
        place(layout,gap)
        return layout
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val scroll = ScrollView(this).apply { setBackgroundColor(bg) }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            scroll.setOnApplyWindowInsetsListener { view,i ->
                val safe = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left,safe.top,safe.right,safe.bottom)
                i
            }
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(21),dp(24),dp(21),dp(28))
        }
        scroll.addView(body,ViewGroup.LayoutParams(-1,-2))
        setContentView(scroll)
        with(body) {
            val title = section(row=true)
            title.label("追剧助手",26,ink,true,weight=1f)
            title.label("●  纯离线",13,mint,true).apply {
                background = rounded(Color.rgb(25,51,45),13)
                setPadding(dp(12),dp(6),dp(12),dp(6))
            }
            val hero = section(22,21,Color.rgb(26,46,42))
            hero.label("抖音  /  短剧连播",13,mint,true)
            heading = hero.label("",26,ink,true,12)
            subtitle = hero.label("",14,Color.rgb(196,216,208),false,6)
            action = Button(this@MainActivity).apply {
                setTextColor(bg)
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                background = rounded(mint,15)
                minHeight = dp(54)
                setOnClickListener {
                    when {
                        prefs.getBoolean(RUN,false) -> setRun(false)
                        !DramaService.connected -> permissions()
                        else -> setRun(true)
                    }
                }
            }
            hero.place(action,18)

            val controls = section(16,18,panel)
            val serviceRow = controls.section(row=true)
            serviceRow.label("无障碍服务",16,ink,true,weight=1f)
            service = serviceRow.label("",14,mint)
            serviceRow.minimumHeight = dp(46)
            serviceRow.setOnClickListener { permissions() }
            val separator = View(this@MainActivity).apply { setBackgroundColor(Color.rgb(52,60,67)) }
            controls.addView(separator, LinearLayout.LayoutParams(-1,dp(1)).apply { topMargin=dp(8) })
            val visionRow = controls.section(8,row=true)
            visionRow.label("离线图像识别",16,ink,true,weight=1f)
            vision = Switch(this@MainActivity).apply {
                contentDescription = "离线图像识别"
                minimumHeight = dp(48)
                isEnabled = Build.VERSION.SDK_INT >= 30
                isChecked = prefs.usingOcr
                setOnCheckedChangeListener { _, value -> prefs.edit().putBoolean(OCR,value).apply() }
            }
            visionRow.place(vision,width=-2)
            controls.label(if (Build.VERSION.SDK_INT >= 30)
                "读不到提示控件时，截取前台抖音窗口或屏幕，只分析底部提示、商品按钮、短剧栏和中下方的直播入口。截图不保存、不上传。"
                else "Android 10 仅支持控件识别。图像识别需要 Android 11 或更高版本。",13,sub)
            val stats = section(16,18,panel)
            val totals = stats.section(row=true)
            totals.label("累计上滑",15,ink,true,weight=1f)
            counter = totals.label("",18,mint,true)
            recent = stats.label("",13,sub,top=7)
            label("请竖屏全屏播放短剧，离开抖音或锁屏后自动暂停。开启离线识别后，还能识别短剧栏上方带红色「查看详情」按钮的商品卡。只上滑，不点击商品或直播入口。",13,sub,top=18)
            label("使用说明与开源许可  ›",14,mint,true,top=8).apply {
                minHeight = dp(48)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { about() }
            }
        }
    }

    private fun setRun(value: Boolean) {
        prefs.edit().putBoolean(RUN,value).apply()
        refresh()
    }

    private fun permissions() {
        AlertDialog.Builder(this)
            .setTitle("启用无障碍服务")
            .setMessage("在系统的「已安装的应用」或「下载的服务」中打开「追剧助手」，再返回这里开始辅助。\n\n此权限可读取界面、截屏和发送手势。本应用只在开启辅助且抖音位于前台时识别提示。可随时暂停，或在系统设置里撤销授权。")
            .setPositiveButton("打开系统设置") { _,_ ->
                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                catch (_: Exception) { Toast.makeText(this,"请在系统设置中搜索无障碍",Toast.LENGTH_LONG).show() }
            }.setNegativeButton("取消",null).show()
    }

    private fun about() {
        AlertDialog.Builder(this).setTitle("追剧助手  1.2.0")
            .setMessage("支持抖音标准版竖屏短剧中的继续看剧提示和直播预览。开启离线识别后，还支持短剧选集栏上方带红色「查看详情」按钮的商品卡。单独看到「直播中」或「查看详情」不会上滑。\n\n识别到倒计时会等待，同类画面确认两次后才上滑。如果提示持续存在，间隔至少 12 秒再确认，最多补滑一次。\n\n自动化操作可能受到平台限制。累计次数表示系统完成手势，不代表下一集已成功播放。\n\n本机保存开关、计数和最近一次运行结果。最近 48 条诊断状态只留在内存中，不含截图和识别文字。无网络权限，无第三方订阅。\n\n复用 GKD v1.13.2 的选择器及手势实现，按 GPL-3.0-only 提供。识别采用 PP-OCRv4、RapidOCR 模型及 ONNX Runtime。")
            .setPositiveButton("知道了",null)
            .setNeutralButton("许可文本") { _,_ ->
                val names = assets.list("licenses").orEmpty()
                AlertDialog.Builder(this).setItems(names) { _,i ->
                    val text = assets.open("licenses/"+names[i]).bufferedReader().use { it.readText() }
                    AlertDialog.Builder(this).setTitle(names[i]).setMessage(text).setPositiveButton("关闭",null).show()
                }.show()
            }.show()
    }

    private fun refresh() {
        val ready = DramaService.connected
        val running = prefs.getBoolean(RUN,false)
        service.text = if (ready) "已连接  ›" else "去开启  ›"
        heading.text = when {
            !ready -> "等待授权"
            running -> "辅助已开启"
            else -> "准备好追剧了"
        }
        subtitle.text = when {
            !ready -> "先开启系统无障碍服务，再回来启动辅助。"
            running -> "打开抖音短剧，助手会在确认符合条件的提示或广告后上滑。"
            else -> "开启后，在前台抖音中识别继续看剧提示和短剧直播预览。"
        }
        action.text = when {
            running -> "暂停辅助"
            !ready -> "前往授权"
            else -> "开始辅助"
        }
        vision.isChecked = prefs.usingOcr
        counter.text = prefs.getInt(COUNT,0).toString()+" 次"
        val stamp = prefs.getLong(WHEN,0L)
        recent.text = if (stamp == 0L) "还没有执行过手势" else
            SimpleDateFormat("MM-dd  HH:mm", Locale.CHINA).format(Date(stamp))+"    "+prefs.getString(LAST,"")
    }

    private val refreshLater = Runnable { refresh() }
    override fun onResume() {
        super.onResume()
        refresh()
        action.postDelayed(refreshLater, 900)
    }
    override fun onPause() {
        action.removeCallbacks(refreshLater)
        super.onPause()
    }
}
