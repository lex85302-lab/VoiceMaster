package com.voicemaster

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.*

data class Settings(
    var pitch: Double = -0.8,
    var bass: Double = 1.5,
    var clarity: Double = 2.5,
    var comp: Double = 0.5,
    var deess: Double = 0.4,
    var lufs: Double = -15.0,
    var gap: Double = 0.5,
    var musicDb: Double = -20.0,
    var maxPause: Double = 0.0
)

class FloatList {
    private var a = FloatArray(1 shl 16)
    private var n = 0
    fun add(v: Float) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
    fun toArray(): FloatArray = a.copyOf(n)
}

object Processor {
    @Volatile var cancel = false

        private fun quietPoint(x: FloatArray, around: Int, sr: Int): Int {
        val win = sr / 20
        val from = max(win, around - 2 * sr)
        val to = min(x.size - win, around + 2 * sr)
        var best = around
        var bestE = Double.MAX_VALUE
        var i = from
        while (i < to) {
            var e = 0.0
            var j = 0
            while (j < win) { val v = x[i + j]; e += v * v; j += 8 }
            if (e < bestE) { bestE = e; best = i + win / 2 }
            i += win / 2
        }
        return best
        }

    /** sink(samples, channels). Return = (sampleRate, channels) */
    fun decode(ctx: Context, uri: Uri, maxFrames: Long, sink: (ShortArray, Int) -> Unit): Pair<Int, Int> {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { track = i; fmt = f; break }
        }
        check(track >= 0 && fmt != null) { "Audio track မတွေ့ပါ" }
        ex.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(fmt!!.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        var total = 0L
        while (!outDone) {
            check(!cancel) { "ရပ်လိုက်ပါပြီ" }
            if (!inDone) {
                val ii = codec.dequeueInputBuffer(10000)
                if (ii >= 0) {
                    val buf = codec.getInputBuffer(ii)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inDone = true
                    } else {
                        codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 10000)
            if (oi >= 0) {
                val ob = codec.getOutputBuffer(oi)!!
                if (info.size > 0) {
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    val sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val arr = ShortArray(sb.remaining())
                    sb.get(arr)
                    sink(arr, ch)
                    total += arr.size / ch
                }
                codec.releaseOutputBuffer(oi, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true
                if (total >= maxFrames) outDone = true
            } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val nf = codec.outputFormat
                sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
        }
        codec.stop(); codec.release(); ex.release()
        return Pair(sr, ch)
    }

    fun run(
        ctx: Context, voices: List<Uri>, music: Uri?, s: Settings,
        preview: Boolean, say: (String) -> Unit
    ): Uri {
        cancel = false

        // ---------- 1) Voice clip တစ်ခုချင်း ပြင်ပြီး temp ဖိုင်ထဲ ဆက်ရေး ----------
        val vf = File(ctx.cacheDir, "voice.raw")
        var voiceFrames = 0
        DataOutputStream(BufferedOutputStream(FileOutputStream(vf), 1 shl 16)).use { out ->
            val list = if (preview) voices.take(1) else voices
            for ((idx, uri) in list.withIndex()) {
                check(!cancel) { "ရပ်လိုက်ပါပြီ" }
                say("Voice ${idx + 1}/${list.size} ကို ပြင်နေပါတယ်…")
                                val maxF = if (preview) 40L * 48000 else Long.MAX_VALUE
                val tmp = File(ctx.cacheDir, "clip.pcm")
                val (sr, _) = BufferedOutputStream(FileOutputStream(tmp), 1 shl 16).use { bos ->
                    decode(ctx, uri, maxF) { arr, ch ->
                        val frames = arr.size / ch
                        val bb = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (f in 0 until frames) {
                            var sum = 0
                            for (c in 0 until ch) sum += arr[f * ch + c]
                            bb.putShort((sum / ch).toShort())
                        }
                        bos.write(bb.array())
                    }
                }
                RandomAccessFile(tmp, "r").use { raf ->
                    val totalS = raf.length() / 2
                    val chunkLen = sr * 45L
                    var pos = 0L
                    while (pos < totalS) {
                        check(!cancel) { "ရပ်လိုက်ပါပြီ" }
                        val remain = totalS - pos
                        val take = if (remain <= chunkLen + sr * 10L) remain
                                   else min(remain, chunkLen + 2L * sr)
                        val bytes = ByteArray((take * 2).toInt())
                        raf.seek(pos * 2)
                        raf.readFully(bytes)
                        val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val piece = FloatArray(take.toInt()) { sb.get(it) / 32768f }
                        val cut = if (take == remain) piece.size else quietPoint(piece, chunkLen.toInt(), sr)
                        val seg = if (cut == piece.size) piece else piece.copyOfRange(0, cut)
                        pos += seg.size
                        val y = Dsp.voiceChain(seg, sr, s, preview)
                        val mt = Dsp.LufsMeter()
                        for (v in y) mt.add(v)
                        val cl = mt.lufs()
                        if (cl > -60) {
                            val cg = 10.0.pow((-20.0 - cl) / 20).coerceIn(0.1, 10.0).toFloat()
                            for (i in y.indices) y[i] *= cg
                        }
                        for (v in y) out.writeFloat(v)
                        voiceFrames += y.size
                        if (preview) break
                    }
                }

                
                if (!preview) {
                    val g = (s.gap * Dsp.SR).toInt()
                    for (k in 0 until g) out.writeFloat(0f)
                    voiceFrames += g
                }
            }
        }

        // ---------- 2) Loudness တိုင်း ----------
        say("Loudness တိုင်းနေပါတယ်…")
        val meter = Dsp.LufsMeter()
        DataInputStream(BufferedInputStream(FileInputStream(vf), 1 shl 16)).use { inp ->
            for (i in 0 until voiceFrames) meter.add(inp.readFloat())
        }
        val measured = meter.lufs()
        val gain = if (measured < -69) 1f
        else 10.0.pow((s.lufs - measured) / 20).coerceIn(0.05, 30.0).toFloat()

        // ---------- 3) Music ပြင်ဆင် ----------
        var mm: ShortBuffer? = null
        var mCh = 2
        var mFrames = 0L
        var mRate = 48000
        if (music != null && !preview) {
            say("Music ပြင်ဆင်နေပါတယ်…")
            val mf = File(ctx.cacheDir, "music.raw")
            val (sr, ch) = BufferedOutputStream(FileOutputStream(mf), 1 shl 16).use { bos ->
                decode(ctx, music, Long.MAX_VALUE) { arr, _ ->
                    val bb = ByteBuffer.allocate(arr.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                    bb.asShortBuffer().put(arr)
                    bos.write(bb.array())
                }
            }
            val len = mf.length()
            if (len > 4096) {
                mCh = ch; mRate = sr
                mFrames = len / 2 / ch
                mm = RandomAccessFile(mf, "r").channel
                    .map(FileChannel.MapMode.READ_ONLY, 0, len)
                    .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            }
        }
        val m = mm
        val mStep = mRate.toDouble() / Dsp.SR
        val fadeF = mRate.toDouble()

        val lead = if (m != null) 2 * Dsp.SR else 0
        val tail = if (m != null) 4 * Dsp.SR else 0
        val total = lead + voiceFrames + tail

        // ---------- 4) Output နေရာ ----------
        val outUri: Uri
        val os: OutputStream
        var cv: ContentValues? = null
        if (preview) {
            val f = File(ctx.cacheDir, "preview.wav")
            os = FileOutputStream(f)
            outUri = Uri.fromFile(f)
        } else {
            cv = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "narration_${System.currentTimeMillis() / 1000}.wav")
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/VoiceMaster")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            outUri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv)!!
            os = ctx.contentResolver.openOutputStream(outUri)!!
        }

        // ---------- 5) Mix ----------
        val envAtt = exp(-1.0 / (0.005 * Dsp.SR))
        val envRel = exp(-1.0 / (0.15 * Dsp.SR))
        val dAtk = 1 - exp(-1.0 / (0.04 * Dsp.SR))
        val dRel = 1 - exp(-1.0 / (0.7 * Dsp.SR))
        var env = 0.0
        var duck = 0.0
        var mg = 0f
        val chunk = ByteArray(8192)
        var ci = 0
        BufferedOutputStream(os, 1 shl 16).use { bo ->
            bo.write(Dsp.wavHeader(total.toLong()))
            DataInputStream(BufferedInputStream(FileInputStream(vf), 1 shl 16)).use { vin ->
                for (i in 0 until total) {
                    if ((i and 0x1FFFF) == 0) {
                        check(!cancel) { "ရပ်လိုက်ပါပြီ" }
                        say("Mixing… ${i * 100L / total}%")
                    }
                    val vi = i - lead
                    val v = if (vi >= 0 && vi < voiceFrames) vin.readFloat() * gain else 0f

                    var ml = 0f
                    var mr = 0f
                    if (m != null && mFrames > 0) {
                        val a = abs(v).toDouble()
                        env = a + (if (a > env) envAtt else envRel) * (env - a)
                        val target = if (env > 0.015) 1.0 else 0.0
                        duck += (target - duck) * (if (target > duck) dAtk else dRel)
                        if ((i and 63) == 0) mg = 10.0.pow((s.musicDb + 8.0 * (1.0 - duck)) / 20).toFloat()

                        val p = (i.toDouble() * mStep) % mFrames
                        val i0 = p.toLong()
                        val fr = (p - i0).toFloat()
                        val i1 = if (i0 + 1 >= mFrames) 0L else i0 + 1
                        val cr = if (mCh > 1) 1 else 0
                        val l0 = m.get((i0 * mCh).toInt()).toFloat()
                        val l1 = m.get((i1 * mCh).toInt()).toFloat()
                        val r0 = m.get((i0 * mCh + cr).toInt()).toFloat()
                        val r1 = m.get((i1 * mCh + cr).toInt()).toFloat()
                        val fd = min(1.0, min(p / fadeF, (mFrames - p) / fadeF)).toFloat()
                        val fo = min(1f, (total - i) / (3f * Dsp.SR))
                        val k = mg * fd * fo / 32768f
                        ml = (l0 + (l1 - l0) * fr) * k
                        mr = (r0 + (r1 - r0) * fr) * k
                    }

                    val l = (Dsp.soft(v + ml) * 32767f).toInt().coerceIn(-32768, 32767)
                    val r = (Dsp.soft(v + mr) * 32767f).toInt().coerceIn(-32768, 32767)
                    chunk[ci++] = l.toByte(); chunk[ci++] = (l shr 8).toByte()
                    chunk[ci++] = r.toByte(); chunk[ci++] = (r shr 8).toByte()
                    if (ci == chunk.size) { bo.write(chunk, 0, ci); ci = 0 }
                }
            }
            if (ci > 0) bo.write(chunk, 0, ci)
        }
        if (cv != null) {
            cv.clear()
            cv.put(MediaStore.Audio.Media.IS_PENDING, 0)
            ctx.contentResolver.update(outUri, cv, null, null)
        }
        say("ပြီးပါပြီ ✅ (Voice loudness မူလ ${"%.1f".format(measured)} LUFS → ${"%.1f".format(s.lufs)})")
        return outUri
    }
}
