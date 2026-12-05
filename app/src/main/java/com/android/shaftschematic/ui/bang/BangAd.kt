package com.android.shaftschematic.ui.bang

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 「邦机械制图」远程配置 / 广告接入。
 * 数据源：https://cjianbang.xyz/bang/feed.php
 * 使用正常 UA 请求（服务端有 Cloudflare 校验，无 UA 会被 1010 拦截）。
 * 纯原生实现，不引入第三方网络库；失败时静默降级，绝不影响制图功能。
 */
private const val FEED_URL = "https://cjianbang.xyz/bang/feed.php"
private const val UA = "Mozilla/5.0 (Linux; Android 13; BangJixie) AppleWebKit/537.36 " +
    "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

data class BangAdItem(val id: String, val title: String, val image: String, val link: String)
data class BangFeed(val slogan: String, val company: String, val ads: List<BangAdItem>)

object BangRemote {
    @Volatile
    var cached: BangFeed? = null

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "*/*")
        return conn
    }

    fun fetch(): BangFeed? {
        val conn = try { open(FEED_URL) } catch (_: Exception) { return cached }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return cached
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)
            val appObj = root.optJSONObject("app")
            val adsArray = root.optJSONArray("ads")
            val ads = mutableListOf<BangAdItem>()
            if (adsArray != null) {
                for (i in 0 until adsArray.length()) {
                    val o = adsArray.optJSONObject(i) ?: continue
                    val image = o.optString("image", "")
                    if (image.isBlank()) continue
                    ads.add(
                        BangAdItem(
                            id = o.optString("id", ""),
                            title = o.optString("title", ""),
                            image = image,
                            link = o.optString("link", "")
                        )
                    )
                }
            }
            val feed = BangFeed(
                slogan = appObj?.optString("slogan", "") ?: "",
                company = appObj?.optString("company", "") ?: "",
                ads = ads
            )
            cached = feed
            feed
        } catch (_: Exception) {
            cached
        } finally {
            try { conn.disconnect() } catch (_: Exception) { }
        }
    }

    fun loadBitmap(url: String): Bitmap? {
        if (url.isBlank()) return null
        val conn = try { open(url) } catch (_: Exception) { return null }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } finally {
            try { conn.disconnect() } catch (_: Exception) { }
        }
    }

    fun hit(context: Context, id: String) {
        Thread {
            val conn = try { open("$FEED_URL?t=hit&id=$id") } catch (_: Exception) { return@Thread }
            try { conn.responseCode } catch (_: Exception) { } finally {
                try { conn.disconnect() } catch (_: Exception) { }
            }
        }.start()
    }
}

/** 首页广告横幅：有广告图则展示，点击跳转并记录；无网络/无广告则静默隐藏。 */
@Composable
fun BangAdBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var feed by remember { mutableStateOf(BangRemote.cached) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(Unit) {
        val f = withContext(Dispatchers.IO) {
            runCatching { BangRemote.fetch() }.getOrNull()
        }
        feed = f
        val image = f?.ads?.firstOrNull()?.image
        if (!image.isNullOrBlank()) {
            bitmap = withContext(Dispatchers.IO) {
                runCatching { BangRemote.loadBitmap(image) }.getOrNull()
            }
        }
    }

    val ad = feed?.ads?.firstOrNull()
    if (ad != null && bitmap != null) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .clickable {
                    BangRemote.hit(context, ad.id)
                    if (ad.link.isNotBlank()) {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ad.link)))
                        } catch (_: Exception) { }
                    }
                },
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = ad.title.ifBlank { "广告" },
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp)
            )
        }
    } else if (!feed?.slogan.isNullOrBlank()) {
        Text(
            text = feed!!.slogan,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = modifier.fillMaxWidth().padding(vertical = 4.dp)
        )
    }
}

/** 关于页的运营主体信息（来自后台 app 配置）。 */
@Composable
fun BangAboutInfo(modifier: Modifier = Modifier) {
    var feed by remember { mutableStateOf(BangRemote.cached) }
    LaunchedEffect(Unit) {
        if (feed == null) {
            feed = withContext(Dispatchers.IO) { runCatching { BangRemote.fetch() }.getOrNull() }
        }
    }
    val info = feed ?: return
    Column(modifier = modifier.fillMaxWidth()) {
        if (info.company.isNotBlank()) {
            Text("运营：${info.company}", style = MaterialTheme.typography.bodySmall)
        }
        if (info.slogan.isNotBlank()) {
            Text(info.slogan, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
