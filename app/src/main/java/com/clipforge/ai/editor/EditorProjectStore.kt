package com.clipforge.ai.editor

import android.content.Context
import android.graphics.Color
import com.clipforge.ai.SubtitleStyle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Small private project library stored in app-internal storage. */
class EditorProjectStore(context: Context) {
    private val dir = File(context.filesDir, "projects").apply { mkdirs() }

    fun save(project: EditorProject): String {
        val id = project.id
        val file = File(dir, "$id.json")
        file.writeText(encode(project).toString())
        return id
    }

    fun list(): List<EditorProject> = dir.listFiles { f -> f.extension == "json" }
        ?.mapNotNull { runCatching { decode(JSONObject(it.readText())) }.getOrNull() }
        ?.sortedByDescending { it.title } ?: emptyList()

    fun load(id: String): EditorProject? {
        val file = File(dir, "$id.json")
        return runCatching { if (file.isFile) decode(JSONObject(file.readText())) else null }.getOrNull()
    }

    fun delete(project: EditorProject) {
        val id = project.videoClips.firstOrNull()?.id ?: project.title.hashCode().toString()
        File(dir, "${project.id}.json").delete()
    }

    private fun encode(p: EditorProject) = JSONObject().apply {
        put("id", p.id); put("title", p.title); put("ratio", p.aspectRatio.name)
        put("videos", JSONArray().also { a -> p.videoClips.forEach { v -> a.put(JSONObject()
            .put("id",v.id).put("uri",v.uriString).put("name",v.displayName).put("duration",v.sourceDurationMs)
            .put("start",v.trimStartMs).put("end",v.trimEndMs).put("speed",v.speed.toDouble())
            .put("volume",v.volume.toDouble()).put("muted",v.muted).put("rotation",v.rotationDegrees)
            .put("flipH",v.flipHorizontal).put("flipV",v.flipVertical).put("scale",v.transformScale.toDouble())
            .put("offsetX",v.transformOffsetX.toDouble()).put("offsetY",v.transformOffsetY.toDouble())) } })
        put("audios", JSONArray().also { a -> p.audioClips.forEach { v -> a.put(JSONObject()
            .put("id",v.id).put("uri",v.uriString).put("title",v.title).put("duration",v.sourceDurationMs)
            .put("start",v.trimStartMs).put("end",v.trimEndMs).put("timeline",v.timelineStartMs)
            .put("volume",v.volume.toDouble()).put("muted",v.muted).put("fadeIn",v.fadeInMs)
            .put("fadeOut",v.fadeOutMs).put("track",v.trackIndex)) } })
        put("subtitles", JSONArray().also { a -> p.subtitleBlocks.forEach { b ->
            val s=b.style
            a.put(JSONObject().put("id",b.id).put("text",b.text).put("start",b.startMs).put("end",b.endMs).put("kind",b.kind)
                .put("style",JSONObject().put("font",s.fontName).put("fontPath",s.fontPath ?: "")
                    .put("size",s.textSize.toDouble()).put("vertical",s.verticalPosition.toDouble())
                    .put("horizontal",s.horizontalPosition.toDouble()).put("textColor",s.textColor)
                    .put("backgroundColor",s.backgroundColor).put("background",s.backgroundEnabled)
                    .put("stroke",s.strokeEnabled).put("strokeColor",s.strokeColor)
                    .put("strokeWidth",s.strokeWidth.toDouble()).put("animation",s.animation).put("case",s.textCase)))
        } })
    }

    private fun decode(o: JSONObject): EditorProject {
        val videos = o.optJSONArray("videos") ?: JSONArray()
        val audios = o.optJSONArray("audios") ?: JSONArray()
        val subtitles = o.optJSONArray("subtitles") ?: JSONArray()
        return EditorProject(
            id=o.optString("id", UUID.randomUUID().toString()),
            title=o.optString("title","Проект"),
            aspectRatio=runCatching { AspectRatioPreset.valueOf(o.optString("ratio")) }.getOrDefault(AspectRatioPreset.RATIO_9_16),
            videoClips=(0 until videos.length()).mapNotNull { i -> videos.optJSONObject(i)?.let { v -> VideoClip(
                id=v.optString("id"),uriString=v.optString("uri"),displayName=v.optString("name","Клип"),
                sourceDurationMs=v.optLong("duration"),trimStartMs=v.optLong("start"),trimEndMs=v.optLong("end"),
                speed=v.optDouble("speed",1.0).toFloat(),volume=v.optDouble("volume",1.0).toFloat(),
                muted=v.optBoolean("muted"),rotationDegrees=v.optInt("rotation"),flipHorizontal=v.optBoolean("flipH"),
                flipVertical=v.optBoolean("flipV"),transformScale=v.optDouble("scale",1.0).toFloat(),
                transformOffsetX=v.optDouble("offsetX").toFloat(),transformOffsetY=v.optDouble("offsetY").toFloat()
            ) } },
            audioClips=(0 until audios.length()).mapNotNull { i -> audios.optJSONObject(i)?.let { v -> AudioClip(
                id=v.optString("id"),uriString=v.optString("uri"),title=v.optString("title","Аудио"),
                sourceDurationMs=v.optLong("duration"),trimStartMs=v.optLong("start"),trimEndMs=v.optLong("end"),
                timelineStartMs=v.optLong("timeline"),volume=v.optDouble("volume",0.85).toFloat(),
                muted=v.optBoolean("muted"),fadeInMs=v.optLong("fadeIn"),fadeOutMs=v.optLong("fadeOut"),trackIndex=v.optInt("track")
            ) } },
            subtitleBlocks=(0 until subtitles.length()).mapNotNull { i -> subtitles.optJSONObject(i)?.let { b ->
                val s=b.optJSONObject("style") ?: JSONObject()
                SubtitleBlock(id=b.optString("id"),text=b.optString("text"),startMs=b.optLong("start"),endMs=b.optLong("end"),
                    kind=b.optString("kind","subtitle"),style=SubtitleStyle(
                        fontName=s.optString("font","sans-serif"),fontPath=s.optString("fontPath").ifBlank { null },
                        textSize=s.optDouble("size",0.045).toFloat(),verticalPosition=s.optDouble("vertical",0.82).toFloat(),
                        horizontalPosition=s.optDouble("horizontal",0.5).toFloat(),textColor=s.optInt("textColor",Color.WHITE),
                        backgroundColor=s.optInt("backgroundColor",Color.BLACK),backgroundEnabled=s.optBoolean("background",true),
                        strokeEnabled=s.optBoolean("stroke",true),strokeColor=s.optInt("strokeColor",Color.BLACK),
                        strokeWidth=s.optDouble("strokeWidth",3.5).toFloat(),animation=s.optString("animation","Нет"),
                        textCase=s.optString("case","Как введено")
                    ))
            } }
        )
    }
}
