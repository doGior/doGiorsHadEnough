package it.dogior.hadEnough.settings

import it.dogior.hadEnough.*
import it.dogior.hadEnough.util.StreamCenterDevice
import it.dogior.hadEnough.util.StreamCenterLogger
import it.dogior.hadEnough.util.StreamCenterVpnGuard
import it.dogior.hadEnough.util.runCatchingCancellable
import it.dogior.hadEnough.extensions.AppWindows
import it.dogior.hadEnough.extensions.InstalledExtension
import it.dogior.hadEnough.extensions.InstalledExtensionLogos
import it.dogior.hadEnough.extensions.StreamCenterOptionalExtension
import it.dogior.hadEnough.catalog.StreamCenterCatalogDefinition

import android.animation.ArgbEvaluator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.Animation
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnAttach
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.utils.AppContextUtils
import com.lagradost.cloudstream3.utils.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.sin
import kotlin.random.Random

internal class SettingsSurfaceDrawable(
    private var fillColor: Int,
    private val strokeColor: Int,
    private val radius: Float,
    private val joinedRadius: Float,
    private val strokeWidth: Float,
) : Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val radii = FloatArray(8)
    private val rect = RectF()
    private var drawableAlpha = 255
    private var drawableColorFilter: ColorFilter? = null
    private var joinTop = false
    private var joinBottom = false

    fun setColor(color: Int) {
        fillColor = color
        invalidateSelf()
    }

    fun setJoined(top: Boolean, bottom: Boolean) {
        if (joinTop == top && joinBottom == bottom) return
        joinTop = top
        joinBottom = bottom
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        rect.set(bounds)
        if (rect.isEmpty) return
        drawShape(canvas, fillPaint.apply {
            color = scaledAlpha(fillColor)
            colorFilter = drawableColorFilter
        }, 0f)
        if (strokeWidth <= 0f || Color.alpha(strokeColor) == 0) return
        strokePaint.strokeWidth = strokeWidth
        strokePaint.color = scaledAlpha(strokeColor)
        strokePaint.colorFilter = drawableColorFilter
        drawShape(canvas, strokePaint, strokeWidth / 2f)
    }

    private fun drawShape(canvas: Canvas, paint: Paint, inset: Float) {
        val top = ((if (joinTop) joinedRadius else radius) - inset).coerceAtLeast(0f)
        val bottom = ((if (joinBottom) joinedRadius else radius) - inset).coerceAtLeast(0f)
        radii[0] = top; radii[1] = top; radii[2] = top; radii[3] = top
        radii[4] = bottom; radii[5] = bottom; radii[6] = bottom; radii[7] = bottom
        path.reset()
        path.addRoundRect(
            rect.left + inset,
            rect.top + inset,
            rect.right - inset,
            rect.bottom - inset,
            radii,
            Path.Direction.CW,
        )
        canvas.drawPath(path, paint)
    }

    private fun scaledAlpha(color: Int): Int =
        ColorUtils.setAlphaComponent(color, Color.alpha(color) * drawableAlpha / 255)

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        drawableColorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android SDK")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

internal class SettingsRowLayout(context: Context) : LinearLayout(context) {
    private val surfaces = mutableListOf<SettingsSurfaceDrawable>()
    private val fillSurfaces = mutableListOf<SettingsSurfaceDrawable>()
    private var requestedTopMargin: Int? = null
    private var appliedTopMargin: Int? = null

    fun bindSurfaces(all: List<SettingsSurfaceDrawable>, fills: List<SettingsSurfaceDrawable>) {
        surfaces.clear()
        surfaces += all
        fillSurfaces.clear()
        fillSurfaces += fills
    }

    fun setSurfaceFill(color: Int) {
        fillSurfaces.forEach { it.setColor(color) }
    }

    fun joinsPrevious(spacingLimit: Int): Boolean = currentRequestedTopMargin() <= spacingLimit

    fun applyJoin(top: Boolean, bottom: Boolean, hairline: Int) {
        surfaces.forEach { it.setJoined(top, bottom) }
        val params = layoutParams as? MarginLayoutParams ?: return
        val target = if (top) hairline else currentRequestedTopMargin()
        if (params.topMargin != target) params.topMargin = target
        appliedTopMargin = target
    }

    private fun currentRequestedTopMargin(): Int {
        val params = layoutParams as? MarginLayoutParams ?: return 0
        if (requestedTopMargin == null || params.topMargin != appliedTopMargin) {
            requestedTopMargin = params.topMargin
            appliedTopMargin = params.topMargin
        }
        return requestedTopMargin ?: 0
    }

    /** Switches and buttons inside the row that the remote control can reach, from left to right. */
    private fun innerControls(): List<View> = getFocusables(View.FOCUS_RIGHT).filter { it !== this }

    // Android never moves the focus from a view to one drawn inside it, so with the remote control the
    // buttons of a clickable row would be unreachable: right enters the row, left goes back to it.
    override fun focusSearch(direction: Int): View? =
        (if (direction == View.FOCUS_RIGHT) innerControls().firstOrNull() else null) ?: super.focusSearch(direction)

    override fun focusSearch(focused: View?, direction: Int): View? {
        if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) {
            val controls = innerControls()
            val index = controls.indexOf(focused)
            if (index >= 0) {
                val target = when {
                    direction == View.FOCUS_RIGHT -> controls.getOrNull(index + 1)
                    index > 0 -> controls[index - 1]
                    else -> this.takeIf { isFocusable }
                }
                if (target != null) return target
            }
        }
        return super.focusSearch(focused, direction)
    }
}

internal class SettingsGroupColumn(
    context: Context,
    private val spacingLimit: Int,
    private val hairline: Int,
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        regroup()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun regroup() {
        val visible = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }
        visible.forEachIndexed { index, child ->
            val row = child as? SettingsRowLayout ?: return@forEachIndexed
            val previous = visible.getOrNull(index - 1) as? SettingsRowLayout
            val next = visible.getOrNull(index + 1) as? SettingsRowLayout
            row.applyJoin(
                top = previous != null && row.joinsPrevious(spacingLimit),
                bottom = next != null && next.joinsPrevious(spacingLimit),
                hairline = hairline,
            )
        }
    }
}

private class HeaderInfoBadgeShineDrawable(
    private val startColor: Int,
    private val endColor: Int,
    private val strokeColor: Int,
    private val shineColor: Int,
    private val cornerRadius: Float,
) : Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var drawableAlpha = 255
    private var drawableColorFilter: ColorFilter? = null
    private var shineProgress = 0.5f
    private var shineIntensity = 0f

    fun setShine(progress: Float, intensity: Float) {
        shineProgress = progress.coerceIn(0f, 1f)
        shineIntensity = intensity.coerceIn(0f, 1f)
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val badge = RectF(bounds)
        if (badge.isEmpty) return
        fillPaint.shader = LinearGradient(
            badge.left,
            badge.top,
            badge.right,
            badge.bottom,
            intArrayOf(
                ColorUtils.setAlphaComponent(startColor, 176),
                ColorUtils.setAlphaComponent(endColor, 152),
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        fillPaint.alpha = drawableAlpha
        fillPaint.colorFilter = drawableColorFilter
        canvas.drawRoundRect(badge, cornerRadius, cornerRadius, fillPaint)

        val sweepCenter = badge.left + badge.width() * (-0.32f + shineProgress * 1.64f)
        val sweepWidth = badge.width() * 0.30f
        shinePaint.shader = LinearGradient(
            sweepCenter - sweepWidth,
            badge.top,
            sweepCenter + sweepWidth,
            badge.bottom,
            intArrayOf(
                Color.TRANSPARENT,
                ColorUtils.setAlphaComponent(shineColor, (84 * shineIntensity).toInt()),
                ColorUtils.setAlphaComponent(shineColor, (18 * shineIntensity).toInt()),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.38f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        shinePaint.alpha = drawableAlpha
        shinePaint.colorFilter = drawableColorFilter
        val path = Path().apply { addRoundRect(badge, cornerRadius, cornerRadius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(path)
        canvas.drawRect(badge, shinePaint)
        canvas.restore()

        strokePaint.color = ColorUtils.setAlphaComponent(strokeColor, 196)
        strokePaint.alpha = drawableAlpha
        strokePaint.colorFilter = drawableColorFilter
        strokePaint.strokeWidth = (badge.height() * 0.045f).coerceAtLeast(1f)
        canvas.drawRoundRect(badge, cornerRadius, cornerRadius, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        drawableColorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android SDK")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private class SettingsIconTileDrawable(
    private val fillColor: Int,
    private val radius: Float,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var drawableAlpha = 255

    override fun draw(canvas: Canvas) {
        rect.set(bounds)
        if (rect.isEmpty) return
        paint.color = ColorUtils.setAlphaComponent(fillColor, Color.alpha(fillColor) * drawableAlpha / 255)
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android SDK")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private class SettingsParticleBackground(
    context: Context,
    private val showGlow: Boolean,
) : View(context) {
    private data class Particle(
        var x: Float,
        var y: Float,
        val radius: Float,
        val alpha: Int,
        val useAccent: Boolean,
        val speed: Float,
        val phase: Float,
        val sway: Float,
    )

    private val random = Random(481516)
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val particles = MutableList(28) { newParticle() }
    private var active = false
    private var motionPhase = 0f
    private var glowShader: Shader? = null
    private var glowColor = 0
    private val animationFrame = object : Runnable {
        override fun run() {
            if (!active || !isAttachedToWindow) return
            advanceParticles()
            invalidate()
            postOnAnimation(this)
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setActive(enabled: Boolean) {
        active = enabled
        visibility = if (enabled) VISIBLE else GONE
        if (enabled) {
            seedParticles()
            startAnimation()
        } else {
            removeCallbacks(animationFrame)
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) startAnimation()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(animationFrame)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        seedParticles()
        glowShader = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active || width == 0 || height == 0) return
        val accent = Color.parseColor(COLOR_ACCENT)
        val text = Color.parseColor(COLOR_TEXT)
        if (showGlow) drawGlow(canvas, accent)
        particles.forEach { particle ->
            val y = (particle.y - motionPhase * particle.speed * height).mod(height.toFloat())
            val x = particle.x + sin(motionPhase * 6f + particle.phase) * particle.sway
            val pulse = (sin(motionPhase * 9f + particle.phase) + 1f) / 2f
            paint.color = if (particle.useAccent) accent else text
            paint.alpha = (particle.alpha * (0.55f + pulse * 0.45f)).toInt()
            canvas.drawCircle(x, y, particle.radius, paint)
        }
    }

    private fun drawGlow(canvas: Canvas, accent: Int) {
        if (glowShader == null || glowColor != accent) {
            glowColor = accent
            glowShader = RadialGradient(
                width * 0.85f,
                0f,
                maxOf(width, height) * 0.7f,
                intArrayOf(ColorUtils.setAlphaComponent(accent, 30), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        paint.shader = glowShader
        paint.alpha = 255
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
    }

    private fun newParticle(): Particle {
        return Particle(
            x = 0f,
            y = 0f,
            radius = density * (random.nextFloat() * 1.2f + 0.8f),
            alpha = random.nextInt(40, 110),
            useAccent = random.nextInt(3) == 0,
            speed = random.nextFloat() * 0.35f + 0.15f,
            phase = random.nextFloat() * (Math.PI * 2).toFloat(),
            sway = density * (random.nextFloat() * 6f + 2f),
        )
    }

    private fun seedParticles() {
        if (width <= 0 || height <= 0) return
        particles.forEach { particle ->
            particle.x = random.nextFloat() * width
            particle.y = random.nextFloat() * height
        }
    }

    private fun advanceParticles() {
        motionPhase += 0.0006f
    }

    private fun startAnimation() {
        if (!isAttachedToWindow) return
        removeCallbacks(animationFrame)
        postOnAnimation(animationFrame)
    }
}

private class SettingsInteractionFrame(
    context: Context,
    private val onInteraction: () -> Unit,
) : FrameLayout(context) {
    private var lockedHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val particleBackground = getChildAt(0)
        val scrollContent = getChildAt(1)
        if (particleBackground == null || scrollContent == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        if (lockedHeight == 0) {
            measureChildWithMargins(scrollContent, widthMeasureSpec, 0, heightMeasureSpec, 0)
            lockedHeight = scrollContent.measuredHeight
        }
        val layoutParams = scrollContent.layoutParams as ViewGroup.MarginLayoutParams
        val contentWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight -
            layoutParams.leftMargin - layoutParams.rightMargin).coerceAtLeast(0)
        val verticalChrome = paddingTop + paddingBottom +
            layoutParams.topMargin + layoutParams.bottomMargin
        val resolvedHeight = resolveSize(lockedHeight + verticalChrome, heightMeasureSpec)
        val innerHeight = (resolvedHeight - verticalChrome).coerceAtLeast(0)
        scrollContent.measure(
            MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(innerHeight, MeasureSpec.EXACTLY),
        )
        val desiredWidth = scrollContent.measuredWidth + paddingLeft + paddingRight +
            layoutParams.leftMargin + layoutParams.rightMargin
        setMeasuredDimension(
            resolveSizeAndState(desiredWidth, widthMeasureSpec, 0),
            resolvedHeight,
        )
        particleBackground.measure(
            MeasureSpec.makeMeasureSpec(
                (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0),
                MeasureSpec.EXACTLY,
            ),
            MeasureSpec.makeMeasureSpec(
                (measuredHeight - paddingTop - paddingBottom).coerceAtLeast(0),
                MeasureSpec.EXACTLY,
            ),
        )
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onInteraction()
        return super.dispatchTouchEvent(event)
    }
}

data class SettingsScreenAction(
    val label: String,
    val description: String,
    val onInvoke: () -> Unit,
)

abstract class StreamCenterBaseSettingsFragment : BottomSheetDialogFragment() {
    companion object {
        private val restartState = StreamCenterSettingsRestartState()
        private var activeSettingsToast: Toast? = null
        private const val SETTINGS_ROW_HEIGHT_DP = 64
        private const val SETTINGS_ROW_RADIUS_DP = 14
        private const val SETTINGS_ROW_JOINED_RADIUS_DP = 4
        private const val SETTINGS_ROW_ICON_DP = 40
        private const val SETTINGS_ROW_SPACING_DP = 10
        private const val SETTINGS_ROW_DISABLED_ALPHA = 0.5f
        private const val GRID_CARD_SPACING_DP = 10
        private const val TV_SHEET_WIDTH_FRACTION = 0.94f
        private const val TV_DIALOG_WIDTH_FRACTION = 0.86f
        private const val SETTINGS_CATEGORY_HEIGHT_DP = 64
        private const val SETTINGS_CATEGORY_RADIUS_DP = 14
        private const val SETTINGS_CATEGORY_ICON_DP = 40
        private const val SETTINGS_DIALOG_TILE_HEIGHT_DP = 126
        private const val SUBMENU_SCREEN_HEIGHT_RATIO = 0.94f
        private const val CHEVRON_INITIAL_DELAY_MS = 1_800L
        private const val CHEVRON_INTERVAL_MS = 1_600L
        private const val CHEVRON_FORWARD_DURATION_MS = 240L
        private const val CHEVRON_RETURN_DURATION_MS = 360L
        private const val HEADER_INFO_SHINE_CYCLE_MS = 12_000L
        private const val HEADER_INFO_RADIUS_DP = 12
        private const val DISPLAY_FONT_FAMILY = "sans-serif-condensed"
        const val OVERFLOW_SYMBOL = "⋮"
        private const val MEDIUM_FONT_FAMILY = "sans-serif-medium"
        private val openSheets = Collections.newSetFromMap(
            WeakHashMap<StreamCenterBaseSettingsFragment, Boolean>(),
        )

        private fun dismissActiveSettingsToast() {
            activeSettingsToast?.cancel()
            activeSettingsToast = null
        }

        fun closeAllForPlayback() {
            val sheets = synchronized(openSheets) { openSheets.toList() }
            sheets.filter { it.isAdded && !it.isEmbedded }.forEach { it.closeSettingsForNavigation() }
        }
    }

    protected fun markRestartNeeded() {
        restartState.requireRestart()
    }

    protected fun resetRestartNeeded() {
        restartState.reset(sharedPref)
    }

    protected fun consumeRestartNeeded(): Boolean {
        return restartState.consume(sharedPref)
    }

    private var playedEnterAnimation = false
    private val dialogBackdropLayers = mutableListOf<DialogBackdropLayer>()
    private val titleEffectTargets = mutableMapOf<TextView, Pair<String, String>>()
    private val titleGradientAnimations = mutableMapOf<TextView, ValueAnimator>()
    private val titleColorTransitions = mutableMapOf<TextView, TitleColorTransition>()
    private val headerInfoEffectTargets = mutableListOf<HeaderInfoEffectTarget>()
    private var headerInfoShineAnimator: ValueAnimator? = null
    private var headerInfoShinePhase = 0f
    private val particleBackgrounds = mutableListOf<SettingsParticleBackground>()
    private val chevronTargets = mutableListOf<TextView>()
    private var nextChevronIndex = 0
    private val chevronPulse = Runnable { playNextChevronPulse() }

    protected data class SettingsRowViews(
        val view: LinearLayout,
        val badge: View?,
        val title: TextView,
        val summary: TextView?,
    )

    protected data class SettingsChoiceOption<T>(
        val label: String,
        val value: T,
        val badge: String,
        val badgeWebsiteUrl: String? = null,
    )

    private data class HeaderInfoEffectTarget(
        val container: LinearLayout,
        var background: HeaderInfoBadgeShineDrawable? = null,
    )

    private data class HeaderInfoShineFrame(
        val progress: Float,
        val intensity: Float,
    )

    private data class DialogBackdropLayer(
        val dialog: AlertDialog,
        val backdrop: View?,
    )

    private data class TitleColorTransition(
        val fromColor: Int,
        val toColor: Int,
        val originFraction: Float,
    )

    protected val sharedPref: SharedPreferences?
        get() = StreamCenterPlugin.activeSharedPref

    protected val visualAnimationsEnabled: Boolean
        get() = !isTvLikeDevice() && StreamCenterPlugin.areVisualAnimationsEnabled(sharedPref)

    protected val visualBlurEnabled: Boolean
        get() = !isTvLikeDevice() && StreamCenterPlugin.areVisualBlursEnabled(sharedPref)

    protected val visualTitleEffectsEnabled: Boolean
        get() = !isTvLikeDevice() && StreamCenterPlugin.areVisualTitleEffectsEnabled(sharedPref)

    protected val visualParticlesEnabled: Boolean
        get() = !isTvLikeDevice() && StreamCenterPlugin.areVisualParticlesEnabled(sharedPref)

    protected val visualPublicIpEnabled: Boolean
        get() = StreamCenterPlugin.shouldShowPublicIp(sharedPref)

    protected val reduceMotion: Boolean
        get() = !visualAnimationsEnabled

    protected val settingsHost: StreamCenterSettings?
        get() = parentFragment as? StreamCenterSettings

    protected val isEmbedded: Boolean
        get() = settingsHost != null

    override fun onCreateAnimation(transit: Int, enter: Boolean, nextAnim: Int): Animation? {
        if (isEmbedded) {
            StreamCenterSettingsNavigation.animation(
                transit = transit,
                entering = enter,
                enabled = !reduceMotion,
                rtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL,
                nextAnim = nextAnim,
            )?.let { return it }
        }
        return super.onCreateAnimation(transit, enter, nextAnim)
    }

    open val screenTitle: String = "StreamCenter"

    open val screenIcon: String? = null

    open val screenAccent: String get() = COLOR_ACCENT

    open fun screenAction(): SettingsScreenAction? = null

    protected fun openScreen(fragment: StreamCenterBaseSettingsFragment, tag: String) {
        val host = settingsHost
        if (host != null) {
            host.push(fragment, tag)
            return
        }
        if (parentFragmentManager.findFragmentByTag(tag) == null) {
            fragment.show(parentFragmentManager, tag)
        }
    }

    protected fun openSearchResult(card: SearchResponse) {
        val activity = closeSettingsForNavigation() ?: return
        AppContextUtils.run { activity.loadSearchResult(card) }
    }

    protected fun closeSettingsForNavigation(): Activity? {
        val activity = activity ?: return null
        val ownWindows = setOfNotNull(dialog?.window?.decorView, settingsHost?.dialog?.window?.decorView)
        (settingsHost ?: this).dismissAllowingStateLoss()
        closeUnderlyingSheets(activity, ownWindows)
        return activity
    }

    protected fun remoteControlCard(): View = navigationRow(
        title = "Telecomando e continuità",
        summary = "In prova · usa il telefono come telecomando della TV",
        icon = "🧪",
        accent = COLOR_EXPERIMENTAL,
    ) { openScreen(StreamCenterRemoteSettingsFragment(), "StreamCenterRemoteSettings") }

    protected fun experimentalBanner(body: String? = null): View = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = cardBackground(tint(COLOR_EXPERIMENTAL, "24"), tint(COLOR_EXPERIMENTAL, "99"), 14)
        layoutParams = verticalParams(top = 4)
        isFocusable = true
        addView(titleText("🧪 Funzione in prova", 15).apply { setTextColor(Color.parseColor(COLOR_EXPERIMENTAL)) })
        body?.let { addView(bodyText(it).apply { layoutParams = verticalParams(top = 4) }) }
    }

    private fun closeUnderlyingSheets(activity: Activity, ownWindows: Set<View>) {
        AppWindows.roots()
            .filter { it !in ownWindows && it.isAttachedToWindow && it.context.hostActivity() === activity }
            .mapNotNull { it.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) }
            .forEach { sheet ->
                runCatching {
                    BottomSheetBehavior.from(sheet).apply {
                        isHideable = true
                        state = BottomSheetBehavior.STATE_HIDDEN
                    }
                }
            }
    }

    private tailrec fun Context.hostActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext?.hostActivity()
        else -> null
    }

    protected fun applyTitleEffect(target: TextView, title: String, accent: String) {
        titleGradientAnimations.remove(target)?.cancel()
        titleColorTransitions.remove(target)
        titleEffectTargets[target] = title to accent
        if (target.width == 0) {
            target.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View?,
                    left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                ) {
                    if (target.width == 0) return
                    target.removeOnLayoutChangeListener(this)
                    titleEffectTargets[target]?.let { (currentTitle, currentAccent) ->
                        updateTitleEffect(target, currentTitle, currentAccent)
                    }
                }
            })
        }
        updateTitleEffect(target, title, accent)
    }

    private fun updateTitleEffect(target: TextView, title: String, accent: String) {
        if (!visualTitleEffectsEnabled) {
            titleGradientAnimations.remove(target)?.cancel()
            titleColorTransitions.remove(target)
            target.paint.shader = null
            target.paint.clearShadowLayer()
            target.setLayerType(View.LAYER_TYPE_NONE, null)
            target.invalidate()
            return
        }
        target.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        target.setShadowLayer(
            dp(5).toFloat(),
            0f,
            0f,
            Color.parseColor(tint(accent, "66")),
        )
        if (target.width == 0) return
        startTitleGradientAnimation(target, title)
    }

    private fun startTitleGradientAnimation(target: TextView, title: String) {
        if (titleGradientAnimations.containsKey(target)) return
        titleColorTransitions[target] = nextTitleColorTransition(target)
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 9_000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = android.view.animation.LinearInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationRepeat(animation: android.animation.Animator) {
                    titleColorTransitions[target] = nextTitleColorTransition(target)
                }
            })
            addUpdateListener {
                updateTitleGradient(target, title, it.animatedValue as Float)
            }
        }
        titleGradientAnimations[target] = animator
        animator.start()
    }

    private fun updateTitleGradient(target: TextView, title: String, phase: Float) {
        if (target.width == 0) return
        val textWidth = target.paint.measureText(title)
        val centeredStart = ((target.width - textWidth) / 2f).coerceAtLeast(0f)
        val transition = titleColorTransitions[target] ?: nextTitleColorTransition(target).also {
            titleColorTransitions[target] = it
        }
        val horizontalOverscan = maxOf(dp(4).toFloat(), textWidth * 0.04f)
        val maximumRadius = kotlin.math.hypot(
            maxOf(transition.originFraction, 1f - transition.originFraction) * textWidth + horizontalOverscan,
            target.height / 2f + dp(2),
        )
        val featherRadius = maxOf(maximumRadius * 0.10f, dp(8).toFloat())
        val gradientRadius = maximumRadius + featherRadius
        val waveFront = featherRadius + maximumRadius * phase.coerceIn(0f, 1f)
        val softEdge = (waveFront / gradientRadius).coerceIn(0.002f, 1f)
        val solidEdge = ((waveFront - featherRadius) / gradientRadius)
            .coerceIn(0.001f, softEdge - 0.001f)
        target.paint.shader = RadialGradient(
            centeredStart + textWidth * transition.originFraction,
            target.height / 2f,
            gradientRadius,
            intArrayOf(transition.toColor, transition.toColor, transition.fromColor),
            floatArrayOf(0f, solidEdge, softEdge),
            Shader.TileMode.CLAMP,
        )
        val glowColor = ColorUtils.blendARGB(transition.fromColor, transition.toColor, phase)
        val glowAlpha = (60f + sin(phase * Math.PI.toFloat()) * 50f).toInt()
        target.setShadowLayer(
            dp(5).toFloat(),
            0f,
            0f,
            ColorUtils.setAlphaComponent(glowColor, glowAlpha),
        )
        target.invalidate()
    }

    private fun nextTitleColorTransition(target: TextView): TitleColorTransition {
        val emberColor = Color.parseColor(COLOR_ACCENT)
        val screenColor = Color.parseColor(COLOR_TEXT)
        val fromColor = titleColorTransitions[target]?.toColor ?: emberColor
        return TitleColorTransition(
            fromColor = fromColor,
            toColor = if (fromColor == emberColor) screenColor else emberColor,
            originFraction = Random.nextFloat(),
        )
    }

    private fun updateHeaderInfoEffect(target: HeaderInfoEffectTarget) {
        if (!visualTitleEffectsEnabled) {
            stopHeaderInfoShineAnimation()
            target.container.background = solid(COLOR_CARD, HEADER_INFO_RADIUS_DP)
            return
        }
        val background = target.background ?: HeaderInfoBadgeShineDrawable(
            startColor = Color.parseColor(COLOR_CARD),
            endColor = Color.parseColor(COLOR_GROUP),
            strokeColor = Color.parseColor(COLOR_STROKE),
            shineColor = Color.parseColor(COLOR_ACCENT),
            cornerRadius = dp(HEADER_INFO_RADIUS_DP).toFloat(),
        ).also { target.background = it }
        target.container.background = background
        if (visualAnimationsEnabled) {
            startHeaderInfoShineAnimation()
        } else {
            stopHeaderInfoShineAnimation()
            background.setShine(0.52f, 0.24f)
        }
    }

    private fun startHeaderInfoShineAnimation() {
        if (headerInfoShineAnimator?.isRunning == true) {
            updateHeaderInfoShineFrame(headerInfoShinePhase)
            return
        }
        headerInfoShinePhase = 0f
        headerInfoShineAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HEADER_INFO_SHINE_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                headerInfoShinePhase = it.animatedValue as Float
                updateHeaderInfoShineFrame(headerInfoShinePhase)
            }
        }
        headerInfoShineAnimator?.start()
    }

    private fun stopHeaderInfoShineAnimation() {
        headerInfoShineAnimator?.cancel()
        headerInfoShineAnimator = null
    }

    private fun updateHeaderInfoShineFrame(phase: Float) {
        val frame = headerInfoShineFrame(phase = phase, start = 0.10f, end = 0.34f)
        headerInfoEffectTargets.forEach { it.background?.setShine(frame.progress, frame.intensity) }
    }

    private fun headerInfoShineFrame(
        phase: Float,
        start: Float,
        end: Float,
    ): HeaderInfoShineFrame {
        val progress = ((phase - start) / (end - start))
        if (progress !in 0f..1f) return HeaderInfoShineFrame(0.5f, 0f)
        val fade = 0.12f
        val intensity = when {
            progress < fade -> progress / fade
            progress > 1f - fade -> (1f - progress) / fade
            else -> 1f
        }
        return HeaderInfoShineFrame(progress, intensity)
    }

    protected fun headerInfoStrip(items: List<Pair<String, String>>): LinearLayout =
        LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(5), dp(3), dp(5))
            items.forEachIndexed { index, (label, value) ->
                if (index > 0) addView(View(context).apply {
                    setBackgroundColor(Color.parseColor(COLOR_STROKE))
                    layoutParams = LinearLayout.LayoutParams(dp(1), dp(20))
                })
                addView(headerInfoCell(label, value))
            }
            HeaderInfoEffectTarget(this).also {
                headerInfoEffectTargets += it
                updateHeaderInfoEffect(it)
            }
        }

    private fun headerInfoCell(label: String, value: String): LinearLayout =
        LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
            contentDescription = "$label $value"
            addView(bodyText(label, 10).apply {
                maxLines = 1
                letterSpacing = 0.02f
                includeFontPadding = false
            })
            addView(bodyText(value, 11).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, dp(2), 0, 0)
                setTextColor(Color.parseColor(if (label == "Versione") COLOR_ACCENT else COLOR_TEXT))
                typeface = if (label == "Commit") {
                    Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                } else {
                    Typeface.DEFAULT_BOLD
                }
            })
        }

    protected fun releaseEffectTargets() {
        titleGradientAnimations.values.forEach { it.cancel() }
        titleGradientAnimations.clear()
        titleColorTransitions.clear()
        titleEffectTargets.clear()
        stopHeaderInfoShineAnimation()
        headerInfoEffectTargets.clear()
    }

    protected open fun refreshVisualEffectBackdrops() {
        dialogBackdropLayers.forEach { layer ->
            layer.backdrop?.apply {
                alpha = 1f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRenderEffect(
                        if (visualBlurEnabled) {
                            RenderEffect.createBlurEffect(
                                dp(7).toFloat(),
                                dp(7).toFloat(),
                                Shader.TileMode.CLAMP,
                            )
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }

    fun refreshVisualEffectsImmediately() {
        (dialog as? BottomSheetDialog)?.dismissWithAnimation = !reduceMotion
        if (reduceMotion) {
            view?.clearAnimation()
            view?.animate()?.cancel()
            view?.apply {
                alpha = 1f
                translationY = 0f
            }
        }
        titleEffectTargets.forEach { (target, values) ->
            updateTitleEffect(target, values.first, values.second)
        }
        headerInfoEffectTargets.forEach(::updateHeaderInfoEffect)
        particleBackgrounds.forEach { it.setActive(visualParticlesEnabled) }
        refreshChevronAnimations()
        refreshVisualEffectBackdrops()
    }


    protected fun refreshVisibleSettingsEffects() {
        val host = settingsHost ?: this as? StreamCenterSettings
        if (host == null) {
            refreshVisualEffectsImmediately()
            return
        }
        host.refreshVisualEffectsImmediately()
        host.childFragmentManager.fragments
            .filterIsInstance<StreamCenterBaseSettingsFragment>()
            .forEach { it.refreshVisualEffectsImmediately() }
    }

    protected fun applyDialogBackdrop(
        alertDialog: AlertDialog,
        onShow: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
    ) {
        var layer: DialogBackdropLayer? = null
        alertDialog.create()
        alertDialog.window?.apply {
            setBackgroundDrawable(
                InsetDrawable(outlined(COLOR_STROKE, COLOR_GROUP, 22), dp(16), dp(24), dp(16), dp(24)),
            )
            if (isTvLikeDevice()) {
                setLayout(
                    (resources.displayMetrics.widthPixels * TV_DIALOG_WIDTH_FRACTION).toInt(),
                    attributes.height,
                )
            }
        }
        styleDialogActionButtons(alertDialog)
        alertDialog.setOnShowListener {
            val backdrop = dialogBackdropLayers.lastOrNull()?.dialog?.window?.decorView
                ?: settingsHost?.view
                ?: view
            layer = DialogBackdropLayer(alertDialog, backdrop).also(dialogBackdropLayers::add)
            backdrop?.apply {
                alpha = 1f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRenderEffect(
                        if (visualBlurEnabled) {
                            RenderEffect.createBlurEffect(
                                dp(7).toFloat(),
                                dp(7).toFloat(),
                                Shader.TileMode.CLAMP,
                            )
                        } else {
                            null
                        },
                    )
                }
            }
            onShow?.invoke()
        }
        alertDialog.setOnDismissListener {
            layer?.let { dismissedLayer ->
                dismissedLayer.backdrop?.apply {
                    alpha = 1f
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRenderEffect(null)
                }
                dialogBackdropLayers.remove(dismissedLayer)
            }
            layer = null
            onDismiss?.invoke()
        }
    }

    private fun styleDialogActionButtons(alertDialog: AlertDialog) {
        styleDialogActionButtons(
            positive = alertDialog.getButton(DialogInterface.BUTTON_POSITIVE),
            neutral = alertDialog.getButton(DialogInterface.BUTTON_NEUTRAL),
            negative = alertDialog.getButton(DialogInterface.BUTTON_NEGATIVE),
        )
        val bar = listOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL)
            .firstNotNullOfOrNull { alertDialog.getButton(it)?.parent as? androidx.appcompat.widget.ButtonBarLayout }
            ?: return
        bar.setAllowStacking(false)
        bar.doOnLayout { stackDialogButtonsIfCrowded(bar) }
    }

    protected fun styleDialogActionButtons(
        positive: android.widget.Button?,
        neutral: android.widget.Button?,
        negative: android.widget.Button?,
    ) {
        positive?.let { button ->
            val destructive = isDestructiveActionLabel(button.text?.toString())
            styleDialogActionButton(button, if (destructive) COLOR_DANGER else COLOR_ACCENT, filled = true)
        }
        neutral?.let { styleDialogActionButton(it, COLOR_ACCENT, filled = false) }
        negative?.let { styleDialogActionButton(it, COLOR_MUTED, filled = false) }
    }

    private fun stackDialogButtonsIfCrowded(bar: LinearLayout) {
        val buttons = listOf(android.R.id.button1, android.R.id.button3, android.R.id.button2)
            .mapNotNull { id -> bar.findViewById<View>(id)?.takeIf { it.visibility == View.VISIBLE } }
        if (buttons.size < 2) return
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val needed = buttons.sumOf { button ->
            button.measure(unspecified, unspecified)
            val margins = button.layoutParams as? ViewGroup.MarginLayoutParams
            button.measuredWidth + (margins?.marginStart ?: 0) + (margins?.marginEnd ?: 0)
        }
        if (needed <= bar.width - bar.paddingLeft - bar.paddingRight) return
        (0 until bar.childCount).map(bar::getChildAt).filterNot { it in buttons }.forEach { it.visibility = View.GONE }
        buttons.forEach(bar::removeView)
        bar.orientation = LinearLayout.VERTICAL
        buttons.forEachIndexed { index, button ->
            bar.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { if (index > 0) topMargin = dp(8) })
        }
    }

    protected fun styleDialogActionButton(button: android.widget.Button, accent: String, filled: Boolean) {
        button.setAllCaps(false)
        button.typeface = Typeface.DEFAULT_BOLD
        button.textSize = 14f
        button.minWidth = dp(96)
        button.minimumWidth = dp(96)
        button.minHeight = dp(44)
        button.minimumHeight = dp(44)
        button.setPadding(dp(20), dp(9), dp(20), dp(9))
        button.stateListAnimator = null
        button.setTextColor(ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed),
                intArrayOf(android.R.attr.state_focused),
                intArrayOf(android.R.attr.state_pressed),
                intArrayOf(),
            ),
            intArrayOf(
                Color.parseColor(COLOR_TEXT),
                Color.parseColor(COLOR_TEXT),
                Color.parseColor(COLOR_TEXT),
                Color.parseColor(accent),
            ),
        ))
        button.background = interactiveBackground(
            fill = tint(accent, if (filled) "26" else "10"),
            accent = accent,
            radius = 999,
            strokeColor = if (filled) tint(accent, "AA") else COLOR_STROKE,
        )
        (button.layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
            marginStart = dp(8)
            button.layoutParams = this
        }
    }

    private fun isDestructiveActionLabel(label: String?): Boolean {
        val normalized = label?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        return normalized.startsWith("elimina") || normalized.startsWith("rimuovi")
    }

    protected fun showCompactActionDialog(
        alertDialog: AlertDialog,
        onDismiss: (() -> Unit)? = null,
    ) {
        applyDialogBackdrop(
            alertDialog = alertDialog,
            onDismiss = onDismiss,
        )
        listOf(
            DialogInterface.BUTTON_POSITIVE,
            DialogInterface.BUTTON_NEUTRAL,
            DialogInterface.BUTTON_NEGATIVE,
        ).forEach { buttonId ->
            alertDialog.getButton(buttonId)?.apply {
                minWidth = 0
                minHeight = 0
                minimumHeight = dp(40)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                textSize = 12f
                setAllCaps(false)
            }
        }
        (alertDialog.getButton(DialogInterface.BUTTON_POSITIVE)?.parent as? androidx.appcompat.widget.ButtonBarLayout)
            ?.apply {
                setAllowStacking(false)
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                minimumHeight = 0
                setPadding(paddingLeft, dp(2), paddingRight, dp(2))
                requestLayout()
            }
        alertDialog.show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        synchronized(openSheets) { openSheets.add(this) }
    }

    override fun onDestroy() {
        synchronized(openSheets) { openSheets.remove(this) }
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.apply {
            dismissWithAnimation = !reduceMotion
            behavior.apply {
                state = BottomSheetBehavior.STATE_EXPANDED
                skipCollapsed = true
                isDraggable = false
            }
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
            if (isTvLikeDevice()) {
                behavior.maxWidth = (resources.displayMetrics.widthPixels * TV_SHEET_WIDTH_FRACTION).toInt()
            }
        }
        if (!playedEnterAnimation) {
            playedEnterAnimation = true
            if (!isEmbedded && !reduceMotion) {
                view?.let { content ->
                    content.alpha = 0f
                    content.translationY = dp(28).toFloat()
                    content.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(220L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
        }
        refreshChevronAnimations()
    }

    override fun onStop() {
        stopChevronAnimations()
        super.onStop()
    }

    override fun onDestroyView() {
        view?.animate()?.cancel()
        particleBackgrounds.forEach { it.setActive(false) }
        particleBackgrounds.clear()
        releaseEffectTargets()
        stopChevronAnimations()
        chevronTargets.clear()
        nextChevronIndex = 0
        super.onDestroyView()
    }

    protected fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    protected fun isTvLikeDevice(): Boolean = StreamCenterDevice.isTvLike(context, sharedPref)

    protected fun settingsRowHeightDp(): Int {
        return if (isTvLikeDevice()) 80 else SETTINGS_ROW_HEIGHT_DP
    }

    protected fun addAdaptiveCardGrid(container: LinearLayout, cards: List<View>) {
        if (!isTvLikeDevice() || cards.size < 2) {
            cards.forEach(container::addView)
            return
        }
        cards.chunked(2).forEach { rowCards ->
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(GRID_CARD_SPACING_DP) }
            }
            rowCards.forEachIndexed { colIndex, card ->
                card.layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f,
                ).apply { if (colIndex > 0) marginStart = dp(GRID_CARD_SPACING_DP) }
                row.addView(card)
            }
            container.addView(row)
        }
    }

    protected fun standardSubmenuMinimumHeight(): Int {
        if (isEmbedded) return 0
        return (resources.displayMetrics.heightPixels * SUBMENU_SCREEN_HEIGHT_RATIO).toInt()
    }

    protected fun groupColumn(): LinearLayout =
        SettingsGroupColumn(requireContext(), dp(SETTINGS_ROW_SPACING_DP), dp(1))

    protected fun rootContainer(): LinearLayout {
        return groupColumn().apply {
            clipChildren = false
            clipToPadding = false
            if (isTvLikeDevice()) {
                setPadding(dp(30), dp(20), dp(30), dp(26))
            } else {
                setPadding(dp(16), dp(14), dp(16), dp(18))
            }
        }
    }

    protected fun scroll(content: LinearLayout, fixedSubmenuHeight: Boolean = false): View {
        if (isEmbedded) {
            return ScrollView(requireContext()).apply {
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                isFillViewport = true
                isVerticalScrollBarEnabled = true
                clipToPadding = false
                setBackgroundColor(Color.TRANSPARENT)
                addView(
                    content,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                requestInitialControlFocus(this)
            }
        }
        val frameHeight = if (fixedSubmenuHeight) {

            standardSubmenuMinimumHeight()
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val frameBackground = sheetFrameBackground()
        val particleBackground = createParticleBackground(showGlow = !fixedSubmenuHeight)
        val scrollView = ScrollView(requireContext()).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            isFillViewport = fixedSubmenuHeight
            isVerticalScrollBarEnabled = fixedSubmenuHeight
            setBackgroundColor(Color.TRANSPARENT)
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        requestInitialControlFocus(scrollView)
        return SettingsInteractionFrame(requireContext()) { dismissActiveSettingsToast() }.apply {
            background = frameBackground
            clipToOutline = true
            addView(
                particleBackground,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                scrollView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    frameHeight,
                ),
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                frameHeight,
            )
        }
    }

    protected fun sheetFrameBackground(): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(COLOR_BACKGROUND))
            val radius = dp(22).toFloat()
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
    }

    protected fun createParticleBackground(showGlow: Boolean): View {
        val background = SettingsParticleBackground(requireContext(), showGlow)
        particleBackgrounds += background
        background.setActive(visualParticlesEnabled)
        return background
    }

    protected fun onSheetInteraction() {
        dismissActiveSettingsToast()
    }

    protected fun scrollableDialogView(content: View): ScrollView {

        return ScrollView(requireContext()).apply {
            isVerticalScrollBarEnabled = false
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun requestInitialControlFocus(root: ViewGroup) {
        root.post {
            if (!root.isAttachedToWindow) return@post
            val currentFocus = root.findFocus()
            if (currentFocus != null && currentFocus !== root) return@post
            findFirstFocusableDescendant(root)?.requestFocus()
        }
    }

    private fun findFirstFocusableDescendant(parent: ViewGroup): View? {
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            if (child.visibility != View.VISIBLE || !child.isEnabled) continue
            if (child.isFocusable) return child
            if (child is ViewGroup) {
                findFirstFocusableDescendant(child)?.let { return it }
            }
        }
        return null
    }

    protected fun header(
        title: String,
        eyebrow: String? = null,
        subtitle: String? = null,
        metadata: List<View> = emptyList(),
        icon: String? = null,
        accent: String = COLOR_ACCENT,
        actionText: String? = null,
        onAction: (() -> Unit)? = null,
        actionWidthDp: Int? = null,
        actionHeightDp: Int? = null,
        actionGravity: Int = Gravity.CENTER_VERTICAL,
        actionTopMarginDp: Int = 0,
        centered: Boolean = false,
        titleEffect: Boolean = false,
    ): LinearLayout {
        if (isEmbedded) {
            return LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                subtitle?.let {
                    addView(
                        bodyText(it, 13).apply {
                            setPadding(dp(2), 0, dp(2), dp(6))
                            layoutParams = LinearLayout.LayoutParams(
                                0,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                1f,
                            )
                        },
                    )
                }
                metadata.forEach(::addView)
            }
        }
        return LinearLayout(requireContext()).apply {

            orientation = if (centered) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (centered) Gravity.CENTER else Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(12))

            icon?.let {
                addView(iconBadge(it, accent, size = 48, marginEnd = 14))
            }

            val texts = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (centered) Gravity.CENTER else Gravity.START
                layoutParams = LinearLayout.LayoutParams(
                    if (centered) ViewGroup.LayoutParams.MATCH_PARENT else 0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    if (centered) 0f else 1f,
                ).apply {
                    if (!centered) marginEnd = dp(8)
                }
            }
            eyebrow?.let {
                texts.addView(counterText(it, 13).apply {
                    typeface = Typeface.create(MEDIUM_FONT_FAMILY, Typeface.NORMAL)
                    setTextColor(Color.parseColor(COLOR_MUTED))
                    setPadding(0, 0, 0, dp(2))
                    if (centered) gravity = Gravity.CENTER
                })
            }
            val headerTitle = titleText(title, if (titleEffect) 28 else 23, true, display = true).apply {
                if (centered) gravity = Gravity.CENTER
            }
            if (titleEffect) applyTitleEffect(headerTitle, title, accent)
            texts.addView(headerTitle)
            subtitle?.let {
                texts.addView(bodyText(it, 13).apply {
                    setPadding(0, dp(4), 0, 0)
                    if (centered) gravity = Gravity.CENTER
                })
            }
            metadata.forEach { texts.addView(it) }
            addView(texts)

            if (actionText != null && onAction != null) {
                val compactAction = actionText.length <= 2
                val actionWidth = actionWidthDp?.let(::dp)
                val actionHeight = actionHeightDp?.let(::dp)
                addView(actionButton(actionText, accent, onAction).apply {
                    minWidth = actionWidth ?: dp(if (compactAction) 42 else 82)
                    minimumHeight = actionHeight ?: dp(40)
                    textSize = if (compactAction) 18f else 13f
                    setPadding(
                        dp(if (compactAction) 10 else 18),
                        dp(8),
                        dp(if (compactAction) 10 else 18),
                        dp(8),
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        actionWidth ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                        actionHeight ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(12)
                        topMargin = dp(actionTopMarginDp)
                        gravity = actionGravity
                    }
                })
            }
        }
    }

    private fun tvScaledTextSize(size: Int): Float {
        return size * if (isTvLikeDevice()) 1.08f else 1f
    }

    protected fun titleText(
        value: String,
        size: Int = 18,
        bold: Boolean = true,
        display: Boolean = false,
    ): TextView {
        return TextView(requireContext()).apply {
            text = value
            textSize = tvScaledTextSize(size)
            setTextColor(Color.parseColor(COLOR_TEXT))
            typeface = when {
                display -> Typeface.create(DISPLAY_FONT_FAMILY, if (bold) Typeface.BOLD else Typeface.NORMAL)
                bold -> Typeface.create(MEDIUM_FONT_FAMILY, Typeface.NORMAL)
                else -> Typeface.DEFAULT
            }
            if (display) includeFontPadding = false
        }
    }

    protected fun bodyText(value: String, size: Int = 13): TextView {
        return TextView(requireContext()).apply {
            text = value
            textSize = tvScaledTextSize(size)
            setTextColor(Color.parseColor(COLOR_MUTED))
            setLineSpacing(dp(1).toFloat(), 1.0f)
        }
    }

    protected fun counterText(value: String, size: Int = 11): TextView {
        return bodyText(value, maxOf(size, 11)).apply {
            letterSpacing = 0.015f
        }
    }

    protected fun sectionLabel(value: String): TextView {
        return bodyText(value, 13).apply {
            typeface = Typeface.create(MEDIUM_FONT_FAMILY, Typeface.NORMAL)
            includeFontPadding = false
            setTextColor(Color.parseColor(COLOR_MUTED))
        }
    }

    protected fun sectionHeading(
        label: String,
        accent: String = COLOR_ACCENT,
        topMargin: Int = 16,
    ): LinearLayout {
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(topMargin + 6), dp(6), dp(8))
            addView(sectionLabel(label))
        }
    }

    protected fun chip(value: String, color: String = COLOR_ACCENT): TextView {
        return TextView(requireContext()).apply {
            text = value
            textSize = 11f
            typeface = Typeface.create(MEDIUM_FONT_FAMILY, Typeface.NORMAL)
            setTextColor(Color.parseColor(color))
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = outlined(tint(color, "4D"), tint(color, "14"), 999)
        }
    }

    protected fun iconBadge(
        emoji: String,
        accent: String = COLOR_ACCENT,
        size: Int = 40,
        marginEnd: Int = 0,
    ): TextView {
        return SettingsGlyphView(requireContext()).apply {
            text = emoji
            // Icona vettoriale a metà del riquadro; testo (numeri, simboli senza icona) leggermente più piccolo.
            glyphScale = 1f
            if (StreamCenterIcons.hasIcon(emoji)) {
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * 0.5f)
            } else {
                textSize = if (size >= 44) 20f else 15f
            }
            typeface = Typeface.create(MEDIUM_FONT_FAMILY, Typeface.NORMAL)
            setTextColor(Color.parseColor(accent))
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = SettingsIconTileDrawable(
                fillColor = Color.parseColor(if (accent == COLOR_ACCENT) COLOR_ACCENT_TILE else tint(accent, "2E")),
                radius = dp(if (size >= 44) 14 else 12).toFloat(),
            )
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply {
                this.marginEnd = dp(marginEnd)
            }
        }
    }

    protected fun chevron(accent: String): TextView {
        return SettingsGlyphView(requireContext()).apply {
            text = "›"
            glyphScale = 1f
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                intArrayOf(Color.parseColor(accent), Color.parseColor(tint(COLOR_MUTED, "B0"))),
            ))
            gravity = Gravity.CENTER
            includeFontPadding = false
            contentDescription = "Apri sezione"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(48)).apply {
                marginStart = dp(4)
            }
        }.also(chevronTargets::add)
    }

    protected open fun shouldAnimateChevrons(): Boolean = false

    protected fun refreshChevronAnimations() {
        stopChevronAnimations()
        val host = view ?: return
        if (!shouldAnimateChevrons()) return
        host.postDelayed(chevronPulse, CHEVRON_INITIAL_DELAY_MS)
    }

    private fun stopChevronAnimations() {
        view?.removeCallbacks(chevronPulse)
        chevronTargets.forEach { chevron ->
            chevron.animate().cancel()
            chevron.translationX = 0f
        }
    }

    private fun playNextChevronPulse() {
        val host = view ?: return
        if (!shouldAnimateChevrons()) {
            stopChevronAnimations()
            return
        }
        chevronTargets.removeAll { chevron -> chevron.parent == null && !chevron.isAttachedToWindow }
        val available = chevronTargets.filter { chevron ->
            val visibleBounds = Rect()
            chevron.isAttachedToWindow &&
                chevron.visibility == View.VISIBLE &&
                chevron.getGlobalVisibleRect(visibleBounds) &&
                !visibleBounds.isEmpty
        }
        if (available.isNotEmpty()) {
            val chevron = available[nextChevronIndex % available.size]
            nextChevronIndex = (nextChevronIndex + 1) % available.size
            chevron.animate().cancel()
            chevron.animate()
                .translationX(dp(5).toFloat())
                .setDuration(CHEVRON_FORWARD_DURATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (!chevron.isAttachedToWindow) return@withEndAction
                    chevron.animate()
                        .translationX(0f)
                        .setDuration(CHEVRON_RETURN_DURATION_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                .start()
        }
        host.postDelayed(chevronPulse, CHEVRON_INTERVAL_MS)
    }

    internal fun catalogSiteBadge(
        catalog: StreamCenterCatalogDefinition,
        marginEnd: Int = 11,
    ): FrameLayout {
        val stremioCatalog = catalog.stremioAddon != null
        return siteIconBadge(
            fallback = if (stremioCatalog) "🔌" else catalog.title.take(1),
            accent = if (stremioCatalog) COLOR_STREMIO else COLOR_ACCENT,
            contentDescription = "Icona di ${catalog.title}",
            iconUrl = catalog.iconUrl,
            websiteUrl = catalog.websiteUrl.takeUnless { stremioCatalog },
            size = 42,
            marginEnd = marginEnd,
        )
    }

    internal fun optionalExtensionBadge(entry: StreamCenterOptionalExtension): FrameLayout =
        siteIconBadge(fallback = entry.icon, accent = COLOR_ACCENT, contentDescription = entry.name, bundledLogo = entry.logo)

    internal fun installedExtensionBadge(extension: InstalledExtension): FrameLayout = siteIconBadge(
        fallback = "\uD83E\uDDE9",
        accent = COLOR_ACCENT,
        contentDescription = "Logo di ${extension.name}",
        iconResolver = { InstalledExtensionLogos.resolve(extension) },
        iconCacheKey = StreamCenterIconStore.extensionKey(extension.downloadUrl),
        showOnlyLoadedImage = true,
    )

    protected fun siteIconBadge(
        fallback: String,
        accent: String,
        contentDescription: String,
        iconUrl: String? = null,
        websiteUrl: String? = null,
        size: Int = 36,
        marginEnd: Int = 12,
        iconResolver: (suspend () -> String?)? = null,
        iconCacheKey: String? = null,
        showOnlyLoadedImage: Boolean = false,
        bundledLogo: String? = null,
    ): FrameLayout {
        return FrameLayout(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply {
                this.marginEnd = dp(marginEnd)
            }
            val fallbackView = iconBadge(fallback, accent, size = size).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            addView(fallbackView)
            val logoView = object : ImageView(requireContext()) {
                override fun setImageDrawable(drawable: Drawable?) {
                    super.setImageDrawable(drawable)
                    if (!showOnlyLoadedImage) {
                        fallbackView.visibility = if (drawable == null) View.VISIBLE else View.INVISIBLE
                    }
                }
            }.apply {
                scaleType = if (showOnlyLoadedImage) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                if (showOnlyLoadedImage) visibility = View.INVISIBLE
                this.contentDescription = contentDescription
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    cornerRadius = dp(8).toFloat()
                }
                clipToOutline = true
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ).apply {
                    val inset = dp(4)
                    setMargins(inset, inset, inset, inset)
                }
            }
            addView(logoView)
            fun showIcon(bitmap: android.graphics.Bitmap) {
                logoView.setImageBitmap(bitmap)
                logoView.visibility = View.VISIBLE
                fallbackView.visibility = View.INVISIBLE
            }
            (bundledLogo?.let(StreamCenterBundledLogos::named) ?: StreamCenterBundledLogos.bitmap(websiteUrl, iconUrl))?.let { bundled ->
                showIcon(bundled)
                return@apply
            }
            val storeKey = when {
                iconUrl != null -> StreamCenterIconStore.urlKey(iconUrl)
                websiteUrl != null -> StreamCenterIconStore.siteKey(websiteUrl)
                else -> iconCacheKey
            } ?: return@apply
            StreamCenterIconStore.cached(storeKey)?.let { preloaded ->
                showIcon(preloaded)
                return@apply
            }
            if (!StreamCenterIconStore.needsRefresh(storeKey) || !StreamCenterVpnGuard.canUseInternet(sharedPref)) {
                return@apply
            }
            val download: suspend () -> android.graphics.Bitmap? = when {
                iconUrl != null -> suspend { StreamCenterIconStore.fetchUrl(iconUrl) }
                websiteUrl != null -> suspend { StreamCenterIconStore.fetchSite(websiteUrl) }
                iconResolver != null -> suspend { StreamCenterIconStore.fetch(storeKey) { listOfNotNull(iconResolver()) } }
                else -> return@apply
            }
            // Icona non ancora precaricata: al posto del simbolo predefinito resta il riquadro vuoto,
            // così non si vede il cambio. Il simbolo compare solo se l'icona non arriva.
            fallbackView.text = ""
            val showFallback = Runnable { fallbackView.text = fallback }
            logoView.doOnAttach {
                logoView.postDelayed(showFallback, 2_500L)
                viewLifecycleOwner.lifecycleScope.launch {
                    val bitmap = withContext(Dispatchers.IO) {
                        runCatchingCancellable { download() }.getOrNull()
                    }
                    logoView.removeCallbacks(showFallback)
                    if (!logoView.isAttachedToWindow) return@launch
                    if (bitmap == null) {
                        fallbackView.text = fallback
                    } else {
                        logoView.alpha = 0f
                        showIcon(bitmap)
                        logoView.animate().alpha(1f).setDuration(160L).start()
                    }
                }
            }
        }
    }

    protected fun addCardTouchFeedback(
        card: ViewGroup,
        accent: String,
        icon: View? = null,
        chevron: View? = null,
    ) {
        card.clipChildren = false
        card.clipToPadding = false
        attachTvFocusHighlight(card, icon)

        fun animateState(pressed: Boolean) {
            chevron?.isPressed = pressed
            if (reduceMotion) return
            val scale = if (pressed) 0.98f else 1f
            val duration = if (pressed) 80L else 140L
            card.animate()
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(duration)
                .setInterpolator(DecelerateInterpolator())
                .start()
            icon?.animate()
                ?.scaleX(if (pressed) 1.035f else 1f)
                ?.scaleY(if (pressed) 1.035f else 1f)
                ?.setDuration(duration)
                ?.setInterpolator(DecelerateInterpolator())
                ?.start()
        }

        card.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> animateState(pressed = true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animateState(pressed = false)
            }
            false
        }
    }

    private fun attachTvFocusHighlight(card: View, icon: View?) {
        if (!isTvLikeDevice()) return
        card.setOnFocusChangeListener { view, hasFocus ->
            icon?.scaleX = if (hasFocus) 1.08f else 1f
            icon?.scaleY = if (hasFocus) 1.08f else 1f
            if (hasFocus) bringFocusIntoView(view)
        }
    }

    private fun bringFocusIntoView(target: View) {
        val margin = dp(28)
        target.post {
            if (!target.isAttachedToWindow) return@post
            target.requestRectangleOnScreen(
                Rect(-margin, -margin, target.width + margin, target.height + margin),
                true,
            )
        }
    }

    protected fun styledSwitch(
        checked: Boolean,
        accent: String = COLOR_ACCENT,
        defaultChecked: Boolean? = null,
        resetTitle: String = "Impostazione",
        onChanged: (Boolean) -> Unit,
    ): SwitchCompat {
        return SwitchCompat(requireContext()).apply {
            isChecked = checked
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(
                states,
                intArrayOf(Color.parseColor(accent), Color.parseColor(COLOR_THUMB_OFF)),
            )
            trackTintList = ColorStateList(
                states,
                intArrayOf(Color.parseColor(tint(accent, "66")), Color.parseColor(COLOR_TRACK_OFF)),
            )
            background = StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_focused),
                    outlined(tint(accent, "D9"), tint(accent, "20"), 999, strokeWidth = 2),
                )
                addState(intArrayOf(), solid(COLOR_TRANSPARENT, 999))
            }
            setPadding(dp(4), dp(2), dp(4), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(12)
            }
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
            defaultChecked?.let { default ->
                resetOnLongPress(this, resetTitle) { isChecked = default }
            }
        }
    }

    protected fun SwitchCompat.drivenByRow(): SwitchCompat = apply { isFocusable = false }

    protected fun resetOnLongPress(view: View, title: String, reset: () -> Unit) {
        StreamCenterSettingReset.bind(view) {
            reset()
            StreamCenterLogger.logMenu(
                action = "Impostazione ripristinata",
                metadata = mapOf("voce" to title),
            )
            saveToast("$title: valore predefinito ripristinato")
        }
    }

    private fun inheritSwitchReset(row: View, trailingViews: List<View>) {
        trailingViews.filterIsInstance<SwitchCompat>().singleOrNull()
            ?.takeIf { it.isLongClickable }
            ?.let { toggle -> StreamCenterSettingReset.bind(row) { toggle.performLongClick() } }
    }

    protected fun switchRow(
        title: String,
        summary: String? = null,
        checked: Boolean,
        defaultChecked: Boolean? = null,
        accent: String = COLOR_ACCENT,
        icon: String? = null,
        leadingView: View? = null,
        strokeColor: String = COLOR_STROKE,
        topMargin: Int = SETTINGS_ROW_SPACING_DP,
        fixedHeight: Boolean = false,
        dimWhenOff: Boolean = true,
        bindChecked: ((Boolean) -> Unit) -> Unit = {},
        onReset: (() -> Unit)? = null,
        onChanged: (Boolean) -> Unit,
    ): LinearLayout {
        lateinit var views: SettingsRowViews
        var suppressChange = false
        val toggle = styledSwitch(checked, accent, defaultChecked, title) { isChecked ->
            if (suppressChange) return@styledSwitch
            StreamCenterLogger.logMenu(
                action = "Impostazione aggiornata",
                metadata = mapOf(
                    "voce" to title,
                    "nuovo_valore" to if (isChecked) "abilitato" else "disabilitato",
                ),
            )
            playToggleFeedback(views.view, views.badge, accent, isChecked)
            if (dimWhenOff) animateRowEnabledAppearance(views.view, isChecked)
            onChanged(isChecked)
        }.drivenByRow()
        views = settingsRow(
            title = title,
            summary = summary,
            icon = icon,
            leadingView = leadingView,
            accent = accent,
            fillColor = COLOR_CARD_ALT,
            strokeColor = strokeColor,
            trailingViews = listOf(toggle),
            topMargin = topMargin,
            fixedHeight = fixedHeight,
            enabledAppearance = checked || !dimWhenOff,
            logAction = false,
        ) { toggle.toggle() }
        bindChecked { value ->
            if (toggle.isChecked != value) {
                suppressChange = true
                toggle.isChecked = value
                suppressChange = false
            }
            if (dimWhenOff) animateRowEnabledAppearance(views.view, value)
        }
        if (onReset != null && defaultChecked != null) {
            val reset = {
                toggle.isChecked = defaultChecked
                onReset()
            }
            resetOnLongPress(toggle, title, reset)
            resetOnLongPress(views.view, title, reset)
        }
        return views.view
    }

    protected val settingsRowDisabledAlpha: Float
        get() = SETTINGS_ROW_DISABLED_ALPHA

    protected fun animateRowEnabledAppearance(row: View, enabled: Boolean) {
        animateViewAlpha(row, if (enabled) 1f else SETTINGS_ROW_DISABLED_ALPHA)
    }

    protected fun animateViewAlpha(view: View, target: Float) {
        if (reduceMotion) {
            view.alpha = target
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.animate()
            .alpha(target)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .start()
    }

    protected fun settingsRow(
        title: String,
        summary: String? = null,
        icon: String? = null,
        accent: String = COLOR_ACCENT,
        fillColor: String = COLOR_CARD,
        strokeColor: String = COLOR_STROKE,
        leadingView: View? = null,
        summaryView: TextView? = null,
        statusView: View? = null,
        trailingViews: List<View> = emptyList(),
        topMargin: Int = SETTINGS_ROW_SPACING_DP,
        fixedHeight: Boolean = false,
        enabledAppearance: Boolean = true,
        disabledAlpha: Float = SETTINGS_ROW_DISABLED_ALPHA,
        touchTarget: View? = trailingViews.lastOrNull(),
        logAction: Boolean = true,
        accessibilityState: (() -> String?)? = null,
        onReset: (() -> Unit)? = null,
        onClick: (() -> Unit)? = null,
    ): SettingsRowViews {
        val rowHeight = settingsRowHeightDp()
        val row = SettingsRowLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(rowHeight)
            val verticalPadding = if (fixedHeight) 10 else 12
            setPadding(dp(14), dp(verticalPadding), dp(8), dp(verticalPadding))
            val surfaces = interactiveSurfaces(
                fill = fillColor,
                accent = accent,
                radius = SETTINGS_ROW_RADIUS_DP,
                strokeColor = if (strokeColor == COLOR_STROKE) COLOR_TRANSPARENT else strokeColor,
            )
            background = surfaces.drawable
            bindSurfaces(surfaces.all, surfaces.fills)
            layoutParams = verticalParams(top = topMargin)
            clipChildren = false
            clipToPadding = false
            alpha = if (enabledAppearance) 1f else disabledAlpha
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (logAction) {
                        StreamCenterLogger.logMenu(
                            action = "Azione impostazioni selezionata",
                            metadata = mapOf("voce" to title),
                        )
                    }
                    onClick()
                }
            }
        }
        val badge = leadingView ?: icon?.let {
            iconBadge(it, accent, size = SETTINGS_ROW_ICON_DP, marginEnd = 14)
        }
        badge?.let(row::addView)
        val titleView = titleText(title, 15, true)
        val resolvedSummary = summaryView ?: summary
            ?.takeIf(String::isNotBlank)
            ?.let { bodyText(it, 13) }
        row.addView(LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
            addView(titleView)
            resolvedSummary?.let {
                it.setPadding(0, dp(2), 0, 0)
                addView(it)
            }
        })
        statusView?.let(row::addView)
        trailingViews.forEach(row::addView)
        row.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: android.view.accessibility.AccessibilityNodeInfo,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                val state = accessibilityState?.invoke()?.trim()?.takeIf(String::isNotBlank)
                val toggleState = trailingViews
                    .filterIsInstance<SwitchCompat>()
                    .firstOrNull()
                    ?.let { toggle -> if (toggle.isChecked) "Attivato" else "Disattivato" }
                val description = buildList {
                    add(title)
                    resolvedSummary?.text?.toString()?.trim()?.takeIf(String::isNotBlank)?.let(::add)
                    (statusView as? TextView)?.text?.toString()?.trim()?.takeIf(String::isNotBlank)?.let(::add)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        state?.let(::add)
                    }
                    toggleState?.let(::add)
                }.distinct().joinToString(". ")
                info.contentDescription = description
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    info.stateDescription = state
                }
            }
        }
        if (onClick != null) addCardTouchFeedback(row, accent, badge, touchTarget)
        if (onReset != null) resetOnLongPress(row, title, onReset)
        else inheritSwitchReset(row, trailingViews)
        return SettingsRowViews(row, badge, titleView, resolvedSummary)
    }

    protected fun navigationRow(
        title: String,
        summary: String,
        icon: String,
        accent: String = COLOR_ACCENT,
        leadingView: View? = null,
        onSummaryReady: ((TextView) -> Unit)? = null,
        onClick: () -> Unit,
    ): LinearLayout {
        val arrow = chevron(accent)
        val row = settingsRow(
            title = title,
            summary = summary,
            icon = icon,
            accent = accent,
            leadingView = leadingView,
            trailingViews = listOf(arrow),
            touchTarget = arrow,
            onClick = onClick,
        )
        row.summary?.let { onSummaryReady?.invoke(it) }
        return row.view
    }

    protected fun <T> showSettingsChoiceDialog(
        title: String,
        options: List<SettingsChoiceOption<T>>,
        selectedValue: T,
        accent: String,
        closeLabel: String? = null,
        defaultValue: T? = null,
        onSelected: (SettingsChoiceOption<T>) -> Unit,
    ) {
        val content = groupColumn().apply {
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        lateinit var dialog: AlertDialog
        val rowViews = mutableListOf<View>()
        options.forEach { option ->
            val selected = option.value == selectedValue
            val selectedBadge = iconBadge("✓", accent, size = 32, marginEnd = 0).apply {
                visibility = if (selected) View.VISIBLE else View.INVISIBLE
            }
            val row = settingsRow(
                title = option.label,
                accent = accent,
                fillColor = COLOR_CARD_ALT,
                strokeColor = if (selected) accent else COLOR_STROKE,
                leadingView = option.badgeWebsiteUrl?.takeIf(String::isNotBlank)?.let { site ->
                    siteIconBadge(
                        fallback = option.badge,
                        accent = accent,
                        contentDescription = option.label,
                        websiteUrl = site,
                        size = 40,
                        marginEnd = 14,
                    )
                } ?: iconBadge(option.badge, accent, size = 40, marginEnd = 14),
                trailingViews = listOf(selectedBadge),
                topMargin = 8,
                accessibilityState = { if (selected) "Selezionata" else "Non selezionata" },
                onReset = defaultValue?.let { default ->
                    {
                        options.firstOrNull { it.value == default }?.let(onSelected)
                        dialog.dismiss()
                    }
                },
            ) {
                StreamCenterLogger.logMenu(
                    action = "Scelta impostazione confermata",
                    metadata = mapOf(
                        "impostazione" to title,
                        "scelta" to option.label,
                    ),
                )
                onSelected(option)
                dialog.dismiss()
            }
            row.view.isSelected = selected
            rowViews.add(row.view)
        }
        addAdaptiveCardGrid(content, rowViews)
        val builder = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle(title))
            .setView(scrollableDialogView(content))
        if (closeLabel != null) builder.setNegativeButton(closeLabel, null)
        dialog = builder.create()
        applyDialogBackdrop(dialog)
        dialog.show()
        rowViews.firstOrNull { it.isSelected }?.let { selectedRow -> selectedRow.post { selectedRow.requestFocus() } }
    }

    protected fun categoryHeaderRow(
        title: String,
        summaryView: TextView,
        icon: String? = null,
        accent: String,
        trailingViews: List<View>,
        titleCompanion: View? = null,
        strokeColor: String = COLOR_TRANSPARENT,
        enabledAppearance: Boolean = true,
        leadingBadge: View? = null,
        onClick: () -> Unit,
    ): SettingsRowViews {
        val header = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(SETTINGS_CATEGORY_HEIGHT_DP)
            setPadding(dp(14), dp(10), dp(8), dp(10))
            background = interactiveBackground(
                COLOR_CARD_ALT,
                accent,
                SETTINGS_CATEGORY_RADIUS_DP,
                strokeColor,
            )
            clipChildren = false
            clipToPadding = false
            alpha = if (enabledAppearance) 1f else 0.55f
            isClickable = true
            isFocusable = true
            setOnClickListener {
                StreamCenterLogger.logMenu(
                    action = "Categoria impostazioni selezionata",
                    metadata = mapOf("categoria" to title),
                )
                onClick()
            }
        }
        val badge = leadingBadge ?: icon?.let {
            iconBadge(
                it,
                accent,
                size = SETTINGS_CATEGORY_ICON_DP,
                marginEnd = 14,
            )
        }
        badge?.let(header::addView)
        val titleView = titleText(title, 16, true, display = true)
        header.addView(LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(titleView)
                titleCompanion?.let(::addView)
            })
            summaryView.setPadding(0, dp(2), 0, 0)
            addView(summaryView)
        })
        trailingViews.forEach(header::addView)
        header.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: android.view.accessibility.AccessibilityNodeInfo,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.contentDescription = listOf(title, summaryView.text?.toString().orEmpty())
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .distinct()
                    .joinToString(". ")
            }
        }
        addCardTouchFeedback(header, accent, badge)
        inheritSwitchReset(header, trailingViews)
        return SettingsRowViews(header, badge, titleView, summaryView)
    }

    protected fun categoryContainer(
        accent: String,
        fillColor: String = COLOR_GROUP,
        strokeColor: String = COLOR_STROKE,
        topMargin: Int = 10,
    ): LinearLayout {
        return groupColumn().apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = cardBackground(fillColor, strokeColor, 18)
            layoutParams = verticalParams(top = topMargin)
        }
    }

    protected fun emptyStateCard(
        title: String,
        accent: String,
        icon: String? = null,
    ): LinearLayout {
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(SETTINGS_CATEGORY_HEIGHT_DP)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBackground(COLOR_CARD, tint(accent, "55"), SETTINGS_ROW_RADIUS_DP)
            layoutParams = verticalParams(top = 8)
            icon?.let { addView(iconBadge(it, accent, size = 40, marginEnd = 14)) }
            addView(titleText(title, 15, true))
        }
    }

    protected fun dialogActionTile(
        icon: String,
        label: String,
        accent: String,
        onClick: () -> Unit,
    ): LinearLayout = dialogActionTile(
        badge = iconBadge(icon, accent, size = 44),
        label = label,
        accent = accent,
        onClick = onClick,
    )

    protected fun dialogActionTile(
        badge: View,
        label: String,
        accent: String,
        onClick: () -> Unit,
    ): LinearLayout {
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(SETTINGS_DIALOG_TILE_HEIGHT_DP)
            setPadding(dp(10), dp(14), dp(10), dp(14))
            background = interactiveBackground(tint(accent, "16"), accent, 16, tint(accent, "72"))
            isClickable = true
            isFocusable = true
            contentDescription = label.replace("\n", " ")
            setOnClickListener {
                StreamCenterLogger.logMenu(
                    action = "Azione dialogo selezionata",
                    metadata = mapOf("azione" to label.replace("\n", " ")),
                )
                onClick()
            }
            addView(badge)
            addView(titleText(label, 14, true).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(8), 0, 0)
            })
            addCardTouchFeedback(this, accent, badge)
        }
    }

    protected fun dialogTitle(value: String, color: String = COLOR_TEXT): TextView {
        return titleText(value, 21, true, display = true).apply {
            setTextColor(Color.parseColor(color))
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(22), dp(24), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    protected fun dialogBrandTitle(
        value: String,
        leadingView: View,
        accent: String,
    ): LinearLayout {
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(18), dp(24), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(leadingView)
            addView(titleText(value, 20, true, display = true).apply {
                setTextColor(Color.parseColor(accent))
                gravity = Gravity.CENTER
            })
        }
    }

    protected fun playToggleFeedback(row: View, badge: View?, accent: String, enabled: Boolean) {
        if (reduceMotion || !enabled) return
        badge?.apply {
            animate().cancel()
            scaleX = 1f
            scaleY = 1f
            animate()
                .scaleX(1.08f)
                .scaleY(1.08f)
                .setDuration(110L)
                .withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
                }
                .start()
        }
    }

    protected fun animateCategoryExpansion(content: View, targetAlpha: Float = 1f) {
        content.animate().cancel()
        if (reduceMotion) {
            content.alpha = targetAlpha
            return
        }
        content.alpha = 0f
        content.animate()
            .alpha(targetAlpha)
            .setDuration(160L)
            .setInterpolator(DecelerateInterpolator())
            .withLayer()
            .start()
    }

    protected fun animateCategoryCollapse(content: View, onFinished: () -> Unit) {
        content.animate().cancel()
        if (reduceMotion) {
            onFinished()
            return
        }
        content.animate()
            .alpha(0f)
            .setDuration(110L)
            .withLayer()
            .withEndAction(onFinished)
            .start()
    }

    protected fun animateCardFill(
        view: View,
        fromColor: String,
        toColor: String,
        strokeColor: String = COLOR_STROKE,
        radius: Int = 14,
    ) {
        val row = view as? SettingsRowLayout
        if (reduceMotion) {
            if (row != null) row.setSurfaceFill(Color.parseColor(toColor))
            else view.background = cardBackground(toColor, strokeColor, radius)
            return
        }
        val drawable = if (row == null) cardBackground(fromColor, strokeColor, radius) as SettingsSurfaceDrawable else null
        drawable?.let { view.background = it }
        ValueAnimator.ofObject(
            ArgbEvaluator(),
            Color.parseColor(fromColor),
            Color.parseColor(toColor),
        ).apply {
            duration = 260L
            addUpdateListener { animator ->
                val color = animator.animatedValue as Int
                row?.setSurfaceFill(color) ?: drawable?.setColor(color)
            }
            start()
        }
    }

    protected fun actionButton(textValue: String, color: String, onClick: () -> Unit): TextView {
        return TextView(requireContext()).apply {
            text = textValue
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed),
                    intArrayOf(android.R.attr.state_focused),
                    intArrayOf(android.R.attr.state_pressed),
                    intArrayOf(),
                ),
                intArrayOf(
                    Color.parseColor(COLOR_TEXT),
                    Color.parseColor(COLOR_TEXT),
                    Color.parseColor(COLOR_TEXT),
                    Color.parseColor(color),
                ),
            ))
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = interactiveBackground(tint(color, "18"), color, 12, strokeColor = tint(color, "88"))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                StreamCenterLogger.logMenu(
                    action = "Pulsante impostazioni selezionato",
                    metadata = mapOf("azione" to textValue),
                )
                onClick()
            }
        }
    }

    protected fun iconButton(
        symbol: String,
        description: String? = null,
        accent: String = COLOR_ACCENT,
        size: Int = 40,
        onClick: () -> Unit,
    ): TextView {
        return SettingsGlyphView(requireContext()).apply {
            text = symbol
            glyphScale = 1f
            if (StreamCenterIcons.hasIcon(symbol)) {
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, (size * 0.45f).coerceAtLeast(16f))
            } else {
                textSize = 16f
            }
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(accent))
            gravity = Gravity.CENTER
            includeFontPadding = false
            contentDescription = description
            isClickable = true
            isFocusable = true
            background = interactiveBackground(tint(accent, "14"), accent, 999, strokeColor = tint(accent, "55"))
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply {
                marginStart = dp(8)
            }
            setOnClickListener {
                StreamCenterLogger.logMenu(
                    action = "Pulsante icona selezionato",
                    metadata = mapOf("azione" to (description ?: symbol)),
                )
                onClick()
            }
        }
    }

    protected fun posterThumb(
        url: String?,
        fallbackIcon: String,
        description: String,
        widthDp: Int = 52,
        heightDp: Int = 76,
    ): FrameLayout {
        val ctx = requireContext()
        return FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(widthDp), dp(heightDp))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor(tint(COLOR_ACCENT, "30")), Color.parseColor(COLOR_CARD)),
            ).apply {
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor(tint(COLOR_ACCENT, "40")))
            }
            clipToOutline = true
            addView(SettingsGlyphView(ctx).apply {
                text = fallbackIcon
                glyphScale = 1f
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, (minOf(widthDp, heightDp) * 0.42f).coerceIn(18f, 28f))
                setTextColor(Color.parseColor(COLOR_ACCENT))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            })
            url?.takeIf(String::isNotBlank)?.let { posterUrl ->
                val image = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = description
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
                addView(image)
                runCatching { ImageLoader.run { image.loadImage(posterUrl) } }
            }
        }
    }

    protected fun heroCountCard(value: String, accent: String, title: String, summary: String): LinearLayout {
        val ctx = requireContext()
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = cardBackground(COLOR_CARD, tint(accent, "55"), 18)
            layoutParams = verticalParams(top = 6)
            addView(titleText(value, 46, true, display = true).apply {
                setTextColor(Color.parseColor(accent))
                minWidth = dp(64)
            })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(14)
                }
                addView(titleText(title, 16, true))
                addView(bodyText(summary, 13).apply { setPadding(0, dp(4), 0, 0) })
            })
        }
    }

    protected fun countBadge(value: String, label: String, color: String, emphasized: Boolean = true): LinearLayout {
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(52)
            addView(titleText(value, if (emphasized) 28 else 22, true, display = true).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(color))
            })
            addView(counterText(label, 11).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            })
        }
    }

    protected fun mediaCard(
        poster: View,
        title: String,
        details: List<View>,
        trailing: View,
        accent: String,
        description: String,
        onClick: () -> Unit,
    ): LinearLayout {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(14), dp(12))
            background = interactiveBackground(COLOR_CARD_ALT, accent, 16, COLOR_STROKE)
            layoutParams = verticalParams(top = 8)
            isClickable = true
            isFocusable = true
            contentDescription = description
            setOnClickListener { onClick() }
        }
        card.addView(poster)
        card.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(10)
            }
            addView(titleText(title, 15, true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            details.forEach(::addView)
        })
        card.addView(trailing)
        addCardTouchFeedback(card, accent, poster)
        return card
    }

    protected fun fractionBar(fraction: Float, color: String): LinearLayout {
        val filled = fraction.coerceIn(0f, 1f)
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            background = solid(tint(COLOR_MUTED, "26"), 999)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply {
                topMargin = dp(10)
            }
            addView(View(context).apply {
                background = solid(color, 999)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, filled)
            })
            addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - filled)
            })
        }
    }

    protected class UsageMeterViews(
        val view: View,
        private val value: TextView,
        private val detail: TextView,
        private val fill: View,
        private val rest: View,
    ) {
        fun update(primary: String, secondary: String, fraction: Float) {
            value.text = primary
            detail.text = secondary
            val filled = fraction.coerceIn(0f, 1f)
            (fill.layoutParams as LinearLayout.LayoutParams).weight = filled
            (rest.layoutParams as LinearLayout.LayoutParams).weight = 1f - filled
            fill.requestLayout()
        }
    }

    protected fun usageMeter(): UsageMeterViews {
        val value = titleText("–", 26, true, display = true)
        val detail = bodyText("", 13).apply { setPadding(0, dp(4), 0, 0) }
        val fill = View(requireContext()).apply {
            background = solid(COLOR_ACCENT, 999)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f)
        }
        val rest = View(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val track = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            background = solid(COLOR_TRACK_OFF, 999)
            layoutParams = verticalParams(top = 12).apply { height = dp(6) }
            addView(fill)
            addView(rest)
        }
        val card = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = cardBackground(COLOR_CARD, COLOR_CARD, 14)
            layoutParams = verticalParams()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(value)
            addView(detail)
            addView(track)
        }
        return UsageMeterViews(card, value, detail, fill, rest)
    }

    protected data class OverflowAction(
        val label: String,
        val enabled: Boolean = true,
        val onInvoke: () -> Unit,
    )

    protected fun overflowButton(
        description: String,
        actions: () -> List<OverflowAction>,
    ): TextView {
        lateinit var button: TextView
        button = iconButton(OVERFLOW_SYMBOL, description, COLOR_MUTED) {
            val items = actions()
            android.widget.PopupMenu(requireContext(), button).apply {
                items.forEachIndexed { index, action ->
                    menu.add(0, index, index, action.label).isEnabled = action.enabled
                }
                setOnMenuItemClickListener { item ->
                    items.getOrNull(item.itemId)?.onInvoke?.invoke()
                    true
                }
                show()
            }
        }
        return button
    }

    protected fun deleteIconButton(
        description: String,
        accent: String = COLOR_DANGER,
        size: Int = 40,
        onClick: () -> Unit,
    ): TextView {
        return iconButton("\uD83D\uDDD1\uFE0F", description, accent, size, onClick)
    }

    protected fun reorderIconButton(
        symbol: String,
        description: String,
        accent: String,
        enabled: Boolean,
        size: Int = 40,
        onClick: () -> Unit,
    ): TextView {
        return iconButton(symbol, description, accent, size, onClick).apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.4f
        }
    }

    protected fun categoryExpandButton(
        expanded: Boolean,
        description: String,
        accent: String,
        size: Int = 40,
        onClick: () -> Unit,
    ): FrameLayout {
        return FrameLayout(requireContext()).apply {
            var transforming = false
            contentDescription = description
            isClickable = true
            isFocusable = true
            background = interactiveBackground(tint(accent, "14"), accent, 999, strokeColor = tint(accent, "55"))
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply {
                marginStart = dp(8)
            }
            val horizontalBar = View(requireContext()).apply {
                background = solid(accent, 999)
                layoutParams = FrameLayout.LayoutParams(dp(14), dp(2), Gravity.CENTER)
            }
            val verticalBar = View(requireContext()).apply {
                background = solid(accent, 999)
                scaleY = if (expanded) 0f else 1f
                alpha = if (expanded) 0f else 1f
                layoutParams = FrameLayout.LayoutParams(dp(2), dp(14), Gravity.CENTER)
            }
            addView(horizontalBar)
            addView(verticalBar)
            setOnClickListener {
                if (transforming) return@setOnClickListener
                if (reduceMotion) {
                    onClick()
                    return@setOnClickListener
                }
                transforming = true
                verticalBar.animate().cancel()
                verticalBar.animate()
                    .scaleY(if (expanded) 1f else 0f)
                    .alpha(if (expanded) 1f else 0f)
                    .setDuration(170L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction(onClick)
                    .start()
            }
        }
    }

    protected fun input(value: String, widthDp: Int? = null): EditText {
        return EditText(requireContext()).apply {
            setText(value)
            setTextColor(Color.parseColor(COLOR_TEXT))
            setHintTextColor(Color.parseColor(COLOR_MUTED))
            textSize = 14f
            setSingleLine(true)
            maxLines = 1
            setSelectAllOnFocus(false)
            minimumHeight = dp(48)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_focused),
                    outlined(COLOR_ACCENT, COLOR_INPUT_FILL, 10),
                )
                addState(intArrayOf(), outlined(COLOR_STROKE, COLOR_INPUT_FILL, 10))
            }
            layoutParams = LinearLayout.LayoutParams(
                widthDp?.let(::dp) ?: 0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                if (widthDp == null) 1f else 0f,
            )
        }
    }

    protected fun verticalParams(top: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(top)
        }
    }

    protected fun solid(color: String, radius: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(radius).toFloat()
        }
    }

    protected fun outlined(
        strokeColor: String,
        fillColor: String,
        radius: Int,
        strokeWidth: Int = 1,
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillColor))
            setStroke(dp(strokeWidth), Color.parseColor(strokeColor))
            cornerRadius = dp(radius).toFloat()
        }
    }

    protected fun cardBackground(
        fillColor: String = COLOR_CARD,
        strokeColor: String = COLOR_STROKE,
        radius: Int = 14,
    ): Drawable = surface(fillColor, strokeColor, radius, 1)

    private fun blendColorHex(base: String, overlay: String, ratio: Float): String {
        val blended = ColorUtils.blendARGB(Color.parseColor(base), Color.parseColor(overlay), ratio)
        return String.format(java.util.Locale.ROOT, "#%08X", blended)
    }

    protected fun interactiveBackground(
        fill: String,
        accent: String,
        radius: Int,
        strokeColor: String = COLOR_STROKE,
    ): Drawable = interactiveSurfaces(fill, accent, radius, strokeColor).drawable

    private class SurfaceSet(
        val drawable: Drawable,
        val all: List<SettingsSurfaceDrawable>,
        val fills: List<SettingsSurfaceDrawable>,
    )

    private fun interactiveSurfaces(
        fill: String,
        accent: String,
        radius: Int,
        strokeColor: String,
    ): SurfaceSet {
        val tv = isTvLikeDevice()
        val focusStroke = if (tv) 5 else 2
        val focusFill = if (tv) blendColorHex(fill, accent, 0.18f) else fill
        val focusedPressed = surface(focusFill, accent, radius, focusStroke)
        val focused = surface(focusFill, accent, radius, focusStroke)
        val pressed = surface(blendColorHex(fill, accent, 0.08f), accent, radius, 1)
        val rest = surface(fill, strokeColor, radius, 1)
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed), focusedPressed)
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), rest)
        }
        val shaped = listOf(focusedPressed, focused, pressed, rest)
        if (tv) return SurfaceSet(states, shaped, listOf(rest))
        val mask = surface("#FFFFFF", COLOR_TRANSPARENT, radius, 0)
        return SurfaceSet(
            RippleDrawable(ColorStateList.valueOf(Color.parseColor(tint(accent, "24"))), states, mask),
            shaped + mask,
            listOf(rest),
        )
    }

    private fun surface(
        fillColor: String,
        strokeColor: String,
        radius: Int,
        strokeWidth: Int,
    ): SettingsSurfaceDrawable {
        return SettingsSurfaceDrawable(
            fillColor = Color.parseColor(fillColor),
            strokeColor = Color.parseColor(strokeColor),
            radius = dp(radius).toFloat(),
            joinedRadius = dp(SETTINGS_ROW_JOINED_RADIUS_DP).toFloat(),
            strokeWidth = dp(strokeWidth).toFloat(),
        )
    }

    protected fun saveToast(message: String) {
        dismissActiveSettingsToast()
        activeSettingsToast = Toast.makeText(requireContext().applicationContext, message, Toast.LENGTH_SHORT).also {
            it.show()
        }
    }

    protected fun openUrl(url: String) {
        if (!StreamCenterVpnGuard.canUseInternet(sharedPref)) {
            saveToast("Attiva una VPN per aprire link esterni")
            return
        }
        StreamCenterLogger.logMenu(
            action = "Apertura collegamento esterno richiesta",
            metadata = mapOf("destinazione" to url),
        )
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            StreamCenterLogger.logMenuError(
                action = "Apertura collegamento esterno non riuscita",
                throwable = it,
                metadata = mapOf("destinazione" to url),
            )
            saveToast("Impossibile aprire il link.")
        }
    }

    protected fun offerRestartPrompt(message: String) {
        val dialogContext = context ?: return
        val appContext = dialogContext.applicationContext
        val alertDialog = AlertDialog.Builder(dialogContext)
            .setCustomTitle(dialogTitle("Riavvia l'app"))
            .setMessage(message)
            .setPositiveButton("Riavvia") { _, _ ->
                restartApplication(appContext)
            }
            .setNegativeButton("Più tardi", null)
            .create()
        applyDialogBackdrop(alertDialog)
        alertDialog.show()
    }

    protected fun restartApplication() {
        val appContext = context?.applicationContext ?: return
        restartApplication(appContext)
    }

    protected fun restartApplication(appContext: Context) {
        StreamCenterLogger.logMenu("Riavvio dell'app confermato")
        val packageManager = appContext.packageManager
        val intent = packageManager.getLaunchIntentForPackage(appContext.packageName)
        val component = intent?.component ?: return
        val restartIntent = Intent.makeRestartActivityTask(component)
        appContext.startActivity(restartIntent)
        android.os.Process.killProcess(android.os.Process.myPid())
        Runtime.getRuntime().exit(0)
    }
}
