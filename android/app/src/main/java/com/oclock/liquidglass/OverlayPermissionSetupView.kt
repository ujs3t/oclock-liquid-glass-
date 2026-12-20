package com.oclock.liquidglass

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import android.util.TypedValue
import kotlin.math.roundToInt

/** Permission guide opened on demand from OClock's Home > System & Security settings. */
class OverlayPermissionSetupView(
    context: Context,
    private val onClose: () -> Unit = {},
    private val onServiceStateChanged: () -> Unit = {},
    private val onRequestScreenCapture: () -> Unit = {}
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val rows = ArrayList<PermissionRow>()
    private val summaryView: TextView
    private val serviceStatusView: TextView
    private val serviceActionView: TextView
    private lateinit var captureStatusView: TextView
    private lateinit var captureActionView: TextView
    private lateinit var errorView: TextView
    private lateinit var volumeCaptureStatusView: TextView
    private lateinit var volumeCaptureActionView: TextView

    private data class PermissionRow(
        val title: String,
        val required: Boolean,
        val granted: (SystemOverlayPermissionSnapshot) -> Boolean,
        val statusView: TextView,
        val actionView: TextView
    )

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true
        setBackgroundColor(Color.argb(174, 0, 0, 0))
        setOnClickListener { close() }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(18f), dp(15f), dp(18f), dp(14f))
            background = roundedBackground(0xF014151B.toInt(), 0x35FFFFFF, 25f)
            elevation = dp(18f).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener { /* Keep taps inside the setup sheet. */ }
        }
        val panelLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER).apply {
            setMargins(dp(16f), dp(30f), dp(16f), dp(24f))
        }
        addView(panel, panelLp)

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val title = TextView(context).apply {
            text = "شريط الحالة ومركز التحكم"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
        }
        header.addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val closeButton = actionChip("إغلاق", isPrimary = false).apply {
            setOnClickListener { close() }
        }
        header.addView(closeButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36f)))
        panel.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val intro = TextView(context).apply {
            text = "اختر الإذن لفتح إعداد Android المقابل. عُد إلى OClock بعد التغيير لتحديث الحالة؛ لا يغيّر هذا الدليل أي إعداد تلقائياً."
            setTextColor(Color.argb(206, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(8f), 0, dp(8f))
        }
        panel.addView(intro, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        summaryView = TextView(context).apply {
            setTextColor(0xFFB9D9FF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
            background = roundedBackground(0x1FFFFFFF, 0x22FFFFFF, 13f)
        }
        panel.addView(summaryView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(7f)
        })

        val scroll = ScrollView(context).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        scroll.addView(list, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        addPermissionRow(
            list,
            title = "خدمة إمكانية الوصول",
            detail = "مطلوبة لعرض الواجهة فوق شريط النظام وإيماءات التنقل عند الإمكان. لا تقرأ شجرة محتوى النوافذ؛ التقاط الشاشة واعتراض مفاتيح الصوت خياران منفصلان ولا يعملان إلا بعد اختيارك.",
            required = true,
            granted = { it.accessibilityOverlay },
            actionLabel = "فتح إعدادات إمكانية الوصول",
            action = { openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        )
        val volumeCaptureCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBackground(0x1C8B69FF, 0x358B69FF, 15f)
        }
        volumeCaptureCard.addView(TextView(context).apply {
            text = "كبسولة الصوت بدلاً من واجهة Android"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        })
        volumeCaptureCard.addView(TextView(context).apply {
            text = "اختياري ومنفصل عن تشغيل خدمة الوصول. عند تفعيله، يعترض OClock أزرار الصوت خارج التطبيق أثناء نشاط التراكب ويغيّر مستوى الصوت دون إظهار واجهة النظام. قد يتعارض ذلك مع اختصارات النظام مثل زر التشغيل + خفض الصوت لالتقاط الشاشة؛ أوقفه هنا للتمرير الطبيعي. إذا لم تكن الخدمة مفعّلة أو تعذرت معالجة المفتاح فسيُمرر إلى Android."
            setTextColor(Color.argb(202, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(4f), 0, dp(8f))
        })
        volumeCaptureStatusView = TextView(context).apply {
            setTextColor(0xFFB9D9FF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        volumeCaptureCard.addView(volumeCaptureStatusView)
        volumeCaptureActionView = actionChip("", isPrimary = true).apply {
            setOnClickListener {
                VolumeKeyCapturePolicy.setEnabled(context, !VolumeKeyCapturePolicy.isEnabled(context))
                refreshPermissions()
            }
        }
        volumeCaptureCard.addView(volumeCaptureActionView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(37f)).apply {
            topMargin = dp(7f)
        })
        list.addView(volumeCaptureCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5f)
            bottomMargin = dp(7f)
        })

        addPermissionRow(
            list,
            title = "الظهور فوق التطبيقات",
            detail = "بديل محدود إذا لم تُفعّل خدمة الوصول؛ نوافذ التطبيق العادية لا تغطي شريط Android.",
            required = false,
            granted = { it.drawOverlays },
            actionLabel = "السماح بالظهور فوق التطبيقات",
            action = { openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
        )
        addPermissionRow(
            list,
            title = "الوصول إلى الإشعارات",
            detail = "يعرض الإشعارات داخل لوحة OClock؛ يبقى اختيارياً لبقية عناصر مركز التحكم.",
            required = false,
            granted = { it.notificationAccess },
            actionLabel = "فتح إعدادات الوصول للإشعارات",
            action = { openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        )
        addPermissionRow(
            list,
            title = "تعديل إعدادات النظام — السطوع",
            detail = "اختياري لبلاطة السطوع: يسمح لها بتغيير مستوى سطوع الجهاز، وليس نافذة OClock فقط.",
            required = false,
            granted = { it.writeSystemSettings },
            actionLabel = "السماح بتعديل إعدادات النظام",
            action = {
                openSettings(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
            }
        )
        addPermissionRow(
            list,
            title = "عدم الإزعاج",
            detail = "مطلوب فقط لبلاطة عدم الإزعاج.",
            required = false,
            granted = { it.notificationPolicy },
            actionLabel = "فتح إذن عدم الإزعاج",
            action = { openSettings(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
        )
        addPermissionRow(
            list,
            title = "البلوتوث القريب",
            detail = "صلاحية تشغيلية على Android 12 فأحدث لقراءة حالة البلوتوث.",
            required = false,
            granted = { it.bluetoothConnect },
            actionLabel = "طلب صلاحية البلوتوث",
            action = { requestRuntimePermission(Manifest.permission.BLUETOOTH_CONNECT, REQUEST_BLUETOOTH) }
        )
        addPermissionRow(
            list,
            title = "إشعارات OClock",
            detail = "مستحسنة لإظهار إشعار الخدمة الأمامية في درج الإشعارات عند تشغيل التراكب؛ سيظل Android يعرض الخدمة في مدير المهام إذا رفضت الإذن.",
            required = false,
            granted = { it.postNotifications },
            actionLabel = "السماح بإشعارات التطبيق",
            action = { requestRuntimePermission(Manifest.permission.POST_NOTIFICATIONS, REQUEST_NOTIFICATIONS) }
        )
        addPermissionRow(
            list,
            title = "قيود البطارية",
            detail = "اختياري. افتح إعدادات تحسين البطارية إذا كان جهازك يوقف الخدمة في الخلفية.",
            required = false,
            granted = { it.batteryOptimizationIgnored },
            actionLabel = "إعدادات تحسين البطارية",
            action = { openBatteryOptimizationSettings() }
        )

        val captureCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBackground(0x1C8B69FF, 0x358B69FF, 15f)
        }
        val captureHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        captureHeader.addView(TextView(context).apply {
            text = "انكسار حي فوق التطبيقات"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        captureStatusView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        captureHeader.addView(captureStatusView)
        captureCard.addView(captureHeader)
        captureCard.addView(TextView(context).apply {
            text = "اختياري: بعد موافقتك في نافذة Android، يلتقط OClock عينة شاشة منخفضة الدقة أثناء الجلسة ليكسر محتوى التطبيقات داخل كبسولة الصوت وإشعار OClock. الإطارات تبقى في الذاكرة فقط ولا تُحفظ أو تُرسل. أوقفه من هنا أو من إشعار الالتقاط؛ قد تظهر التطبيقات المحمية باللون الأسود، وقد تظل نافذة الصوت الأصلية بحسب الشركة المصنّعة."
            setTextColor(Color.argb(202, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(4f), 0, 0)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        captureActionView = actionChip("", isPrimary = true).apply {
            setOnClickListener {
                if (ScreenCaptureService.isRunning) {
                    ScreenCaptureService.stop(context)
                    postDelayed({ refreshPermissions(); onServiceStateChanged() }, 250L)
                } else {
                    try { onRequestScreenCapture() }
                    catch (_: Throwable) {
                        errorView.text = "تعذّر بدء موافقة التقاط الشاشة. أعد فتح OClock وحاول مرة أخرى."
                        errorView.visibility = View.VISIBLE
                    }
                }
            }
        }
        captureCard.addView(captureActionView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(37f)).apply {
            topMargin = dp(8f)
        })
        list.addView(captureCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5f)
            bottomMargin = dp(7f)
        })

        val restrictedSettingsNote = TextView(context).apply {
            val notes = ArrayList<String>(2)
            if (Build.VERSION.SDK_INT >= 33) {
                notes += "إذا كان تفعيل خدمة الوصول محظوراً بعد تثبيت APK: إعدادات Android ← التطبيقات ← OClock زجاج ← ⋮ ← السماح بالإعدادات المقيّدة، ثم ارجع إلى إعدادات إمكانية الوصول."
            }
            val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
            notes += if (listOf("infinix", "xiaomi", "redmi", "huawei", "oppo", "vivo", "samsung").any { manufacturer.contains(it) }) {
                "على بعض أجهزة ${Build.MANUFACTURER} قد يلزم أيضاً تفعيل التشغيل التلقائي أو السماح للتطبيق بالعمل في الخلفية من إعدادات البطارية."
            } else {
                "إذا أوقف جهازك الخدمة في الخلفية، راجع إعدادات التشغيل التلقائي والبطارية الخاصة بالشركة المصنّعة."
            }
            text = notes.joinToString("\n\n")
            setTextColor(Color.argb(205, 255, 221, 158))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBackground(0x18FFCB73, 0x28FFCB73, 14f)
        }
        list.addView(restrictedSettingsNote, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5f)
            bottomMargin = dp(5f)
        })

        val serviceCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBackground(0x1A5EA5FF, 0x315EA5FF, 15f)
        }
        val serviceHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val serviceTitle = TextView(context).apply {
            text = "تشغيل واجهة النظام"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        serviceHeader.addView(serviceTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        serviceStatusView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        serviceHeader.addView(serviceStatusView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        serviceCard.addView(serviceHeader)
        serviceCard.addView(TextView(context).apply {
            text = "بعد منح إذن إمكانية الوصول وتشغيل الخدمة، يبقى شريط OClock فوق اللانشر والتطبيقات أثناء فتح الشاشة. يختفي عند القفل أو إطفاء الشاشة، ويمكن إيقافه من هذا الزر أو إشعار الخدمة."
            setTextColor(Color.argb(190, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(1.5f).toFloat(), 1f)
            setPadding(0, dp(4f), 0, 0)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        serviceActionView = actionChip("", isPrimary = true).apply {
            setOnClickListener {
                errorView.visibility = View.GONE
                if (SystemOverlayService.isRunning) {
                    SystemOverlayService.stop(context)
                    postDelayed({ refreshPermissions(); onServiceStateChanged() }, 300L)
                } else if (!SystemOverlayService.start(context)) {
                    errorView.text = "امنح إذن الظهور فوق التطبيقات أو فعّل خدمة إمكانية الوصول أولاً."
                    errorView.visibility = View.VISIBLE
                } else {
                    postDelayed({ refreshPermissions(); onServiceStateChanged() }, 300L)
                    postDelayed({ refreshPermissions(); onServiceStateChanged() }, 900L)
                }
            }
        }
        serviceCard.addView(serviceActionView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(37f)).apply {
            topMargin = dp(8f)
        })
        list.addView(serviceCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
            bottomMargin = dp(5f)
        })

        errorView = TextView(context).apply {
            setTextColor(0xFFFFB4AB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            visibility = GONE
            setPadding(0, dp(5f), 0, 0)
        }
        panel.addView(errorView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        refreshPermissions()
    }

    fun show() {
        refreshPermissions()
        visibility = View.VISIBLE
        alpha = 0f
        animate().cancel()
        animate().alpha(1f).setDuration(180L).start()
        bringToFront()
        requestFocus()
    }

    fun close() {
        animate().cancel()
        visibility = View.GONE
        onClose()
    }

    fun refreshPermissions() {
        val snapshot = SystemOverlayPermissionPolicy.snapshot(context)
        val volumeCaptureEnabled = VolumeKeyCapturePolicy.isEnabled(context)
        volumeCaptureStatusView.text = when {
            !volumeCaptureEnabled -> "متوقف — أزرار الصوت تمر إلى Android"
            snapshot.accessibilityOverlay -> "مفعّل — خدمة الوصول مفعّلة"
            else -> "مفعّل في OClock، لكن يلزم تفعيل خدمة الوصول يدوياً"
        }
        volumeCaptureStatusView.setTextColor(
            if (volumeCaptureEnabled && snapshot.accessibilityOverlay) 0xFF70E0A0.toInt()
            else if (volumeCaptureEnabled) 0xFFFFC66E.toInt()
            else Color.argb(166, 255, 255, 255)
        )
        volumeCaptureActionView.text = if (volumeCaptureEnabled) "إيقاف اعتراض مفاتيح الصوت" else "تفعيل اعتراض مفاتيح الصوت"
        rows.forEach { row ->
            val granted = row.granted(snapshot)
            row.statusView.text = when {
                granted -> "مفعّل"
                row.required -> "مطلوب"
                else -> "اختياري"
            }
            row.statusView.setTextColor(
                when {
                    granted -> 0xFF70E0A0.toInt()
                    row.required -> 0xFFFFC66E.toInt()
                    else -> Color.argb(166, 255, 255, 255)
                }
            )
            row.actionView.visibility = if (granted) View.GONE else View.VISIBLE
        }
        val captureActive = ScreenCaptureService.isRunning
        captureStatusView.text = if (captureActive) "التقاط بإذنك" else "متوقف"
        captureStatusView.setTextColor(if (captureActive) 0xFF70E0A0.toInt() else Color.argb(166, 255, 255, 255))
        captureActionView.text = if (captureActive) "إيقاف التقاط الشاشة" else "السماح وبدء الالتقاط"

        val serviceActive = SystemOverlayService.isRunning
        val permissionReady = snapshot.accessibilityOverlay || snapshot.drawOverlays
        serviceStatusView.text = when {
            serviceActive && snapshot.accessibilityOverlay -> "يعمل · تغطية كاملة"
            serviceActive && snapshot.drawOverlays -> "يعمل · تراكب محدود"
            serviceActive -> "الخدمة تعمل؛ الإذن غير متاح"
            permissionReady -> "جاهز للتشغيل"
            else -> "الإذن مطلوب"
        }
        serviceStatusView.setTextColor(
            if (serviceActive) 0xFF70E0A0.toInt()
            else if (permissionReady) 0xFFB9D9FF.toInt()
            else 0xFFFFC66E.toInt()
        )
        serviceActionView.text = if (serviceActive) "إيقاف التراكب" else "تشغيل التراكب"
        serviceActionView.isEnabled = serviceActive || permissionReady
        serviceActionView.alpha = if (serviceActionView.isEnabled) 1f else 0.52f
        summaryView.text = when {
            serviceActive && snapshot.accessibilityOverlay -> "الخدمة تعمل بشريط داكن وأيقونات بيضاء فوق اللانشر والتطبيقات ما دامت الشاشة مفتوحة."
            serviceActive && snapshot.drawOverlays -> "الخدمة تعمل بوضع محدود؛ إذن الظهور العادي لا يغطي شريط Android. فعّل إمكانية الوصول للتغطية الكاملة."
            snapshot.accessibilityOverlay -> "إمكانية الوصول مفعّلة؛ ابدأ الخدمة من الزر أدناه لتفعيل التراكب فوق شريط النظام."
            snapshot.drawOverlays -> "إذن الظهور العادي مفعّل، لكنه لا يغطي شريط Android. فعّل إمكانية الوصول للتغطية الكاملة أو شغّل الوضع المحدود."
            else -> "للتغطية الكاملة لشريط النظام ومركز التحكم فوق التطبيقات، فعّل خدمة إمكانية الوصول."
        }
        errorView.visibility = View.GONE
    }

    private fun addPermissionRow(
        list: LinearLayout,
        title: String,
        detail: String,
        required: Boolean,
        granted: (SystemOverlayPermissionSnapshot) -> Boolean,
        actionLabel: String,
        action: () -> Unit
    ) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBackground(0x17FFFFFF, 0x20FFFFFF, 15f)
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val titleView = TextView(context).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 2
        }
        top.addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val statusView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
        }
        top.addView(statusView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8f)
        })
        card.addView(top)

        val detailView = TextView(context).apply {
            text = detail
            setTextColor(Color.argb(185, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(1.5f).toFloat(), 1f)
            setPadding(0, dp(4f), 0, 0)
        }
        card.addView(detailView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val actionView = actionChip(actionLabel, isPrimary = true).apply {
            setOnClickListener {
                errorView.visibility = View.GONE
                try {
                    action()
                } catch (_: Throwable) {
                    errorView.text = "تعذّر فتح صفحة الإعدادات. افتح إعدادات Android يدوياً ثم حدّث الحالة."
                    errorView.visibility = View.VISIBLE
                }
            }
        }
        card.addView(actionView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(37f)).apply {
            topMargin = dp(8f)
        })
        rows.add(PermissionRow(title, required, granted, statusView, actionView))
        list.addView(card, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(7f)
        })
    }

    private fun actionChip(label: String, isPrimary: Boolean): TextView = TextView(context).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        background = roundedBackground(
            if (isPrimary) 0xFF2677D8.toInt() else 0x26FFFFFF,
            if (isPrimary) 0x777DBAFF else 0x28FFFFFF,
            999f
        )
        isClickable = true
        isFocusable = true
    }

    private fun roundedBackground(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(maxOf(1, dp(0.7f)), stroke)
    }

    private fun requestRuntimePermission(permission: String, requestCode: Int) {
        if (Build.VERSION.SDK_INT < 23) return
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            refreshPermissions()
            return
        }
        val activity = context as? Activity
        if (activity == null) {
            errorView.text = "افتح OClock من الشاشة الرئيسية لطلب هذه الصلاحية."
            errorView.visibility = View.VISIBLE
            return
        }
        ActivityCompat.requestPermissions(activity, arrayOf(permission), requestCode)
    }

    private fun openBatteryOptimizationSettings() {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            runCatching { powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true }.getOrDefault(false)
        ) {
            refreshPermissions()
            return
        }
        // Open the system list instead of requesting a package-specific exemption automatically.
        openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    private fun openSettings(intent: Intent) {
        try {
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Throwable) {
            errorView.text = "تعذّر فتح صفحة الإعدادات. افتح إعدادات Android يدوياً ثم حدّث الحالة."
            errorView.visibility = View.VISIBLE
        }
    }

    companion object {
        private const val REQUEST_BLUETOOTH = 9410
        private const val REQUEST_NOTIFICATIONS = 9411
    }
}
