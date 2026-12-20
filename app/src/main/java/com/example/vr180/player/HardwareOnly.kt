package com.example.vr180.player

import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Only hardware video decoders are allowed. Audio decoders are software anyway and must pass, or there is no sound.
 * Software decoding is not allowed as a fallback: when a video exceeds hardware decoding, PlayerActivity downgrades the version; the last version is still handed to the hardware decoder.
 */
object HardwareOnly {
    val codecSelector = MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
        if (MimeTypes.isVideo(mimeType)) all.filter { it.hardwareAccelerated } else all
    }
}
