package cz.marsian.bambutv.presentation.camera

@ConsistentCopyVisibility
internal data class CameraZoom private constructor(
    private val quarters: Int,
    val x: Float,
    val y: Float,
) {
    constructor() : this(MIN_QUARTERS, 0f, 0f)

    val scale get() = quarters / 4f
    val canZoomIn get() = quarters < MAX_QUARTERS
    val canZoomOut get() = quarters > MIN_QUARTERS
    val label get() = "${scale.toString().removeSuffix(".0")}×"

    fun centered() = copy(x = 0f, y = 0f)

    fun zoomBy(steps: Int, viewport: CameraViewport?): CameraZoom {
        val next = (quarters + steps).coerceIn(MIN_QUARTERS, MAX_QUARTERS)
        if (next == MIN_QUARTERS) return CameraZoom()
        val ratio = next.toFloat() / quarters
        val zoom = copy(quarters = next, x = x * ratio, y = y * ratio)
        return viewport?.let(zoom::clamp) ?: zoom
    }

    fun panBy(horizontal: Int, vertical: Int, viewport: CameraViewport): CameraZoom =
        // Panning the visible area right moves the image left.
        copy(
            x = x - horizontal * viewport.width * .04f,
            y = y - vertical * viewport.height * .04f,
        ).clamp(viewport)

    fun clamp(viewport: CameraViewport): CameraZoom {
        val maxX = ((viewport.imageWidth * scale - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((viewport.imageHeight * scale - viewport.height) / 2f).coerceAtLeast(0f)
        return copy(
            x = if (maxX == 0f) 0f else x.coerceIn(-maxX, maxX),
            y = if (maxY == 0f) 0f else y.coerceIn(-maxY, maxY),
        )
    }

    private companion object {
        const val MIN_QUARTERS = 4
        const val MAX_QUARTERS = 12
    }
}

internal data class CameraViewport(val width: Int, val height: Int, val imageAspectRatio: Float) {
    val imageWidth = minOf(width.toFloat(), height * imageAspectRatio)
    val imageHeight = minOf(height.toFloat(), width / imageAspectRatio)
}
