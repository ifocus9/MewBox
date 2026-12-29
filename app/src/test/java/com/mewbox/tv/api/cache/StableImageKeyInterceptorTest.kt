package com.mewbox.tv.api.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StableImageKeyInterceptorTest {

    @Test
    fun `qiniu keeps processing directive and strips volatile sign and timestamp`() {
        val url1 = "https://cdn.example.com/poster.jpg?imageView2/2/w/400&sign=aaa111&t=1700000001"
        val url2 = "https://cdn.example.com/poster.jpg?imageView2/2/w/400&sign=bbb222&t=1700000999"

        val key1 = StableImageKeyInterceptor.stableKey(url1)
        val key2 = StableImageKeyInterceptor.stableKey(url2)

        assertEquals("https://cdn.example.com/poster.jpg?imageView2/2/w/400", key1)
        assertEquals(key1, key2)
    }

    @Test
    fun `aliyun oss keeps process directive and strips auth params`() {
        val url = "https://bucket.oss-cn-hangzhou.aliyuncs.com/covers/a.webp" +
            "?x-oss-process=image/resize,w_400" +
            "&OSSAccessKeyId=LTAI5t123" +
            "&Expires=1700000000" +
            "&Signature=abc%3D" +
            "&x-oss-security-token=stsToken"

        assertEquals(
            "https://bucket.oss-cn-hangzhou.aliyuncs.com/covers/a.webp?x-oss-process=image/resize,w_400",
            StableImageKeyInterceptor.stableKey(url),
        )
    }

    @Test
    fun `aws s3 removes all x-amz params and returns bare path`() {
        val url = "https://s3.example.com/img/cover.png" +
            "?X-Amz-Algorithm=AWS4-HMAC-SHA256" +
            "&X-Amz-Credential=AKIA%2F20261224%2Fus-east-1%2Fs3%2Faws4_request" +
            "&X-Amz-Date=20261224T000000Z" +
            "&X-Amz-Expires=3600" +
            "&X-Amz-Signature=deadbeef"

        assertEquals(
            "https://s3.example.com/img/cover.png",
            StableImageKeyInterceptor.stableKey(url),
        )
    }

    @Test
    fun `tencent cos removes q-sign and security token params`() {
        val url = "https://cos.example.com/p/1.jpeg" +
            "?q-sign-algorithm=sha1" +
            "&q-ak=ak123" +
            "&q-sign-time=1;2" +
            "&q-key-time=1;2" +
            "&q-header-list=" +
            "&q-url-param-list=" +
            "&q-signature=sig123" +
            "&x-cos-security-token=tok" +
            "&w=300"

        assertEquals(
            "https://cos.example.com/p/1.jpeg?w=300",
            StableImageKeyInterceptor.stableKey(url),
        )
    }

    @Test
    fun `cdn auth_key wangsu and tencent cdn params are stripped`() {
        assertEquals(
            "https://ali-cdn.example.com/a.jpg",
            StableImageKeyInterceptor.stableKey("https://ali-cdn.example.com/a.jpg?auth_key=1700000000-0-0-abcdef"),
        )
        assertEquals(
            "https://ws-cdn.example.com/b.webp",
            StableImageKeyInterceptor.stableKey("https://ws-cdn.example.com/b.webp?wstime=65000000&wssecret=deadbeef"),
        )
        assertEquals(
            "https://tx-cdn.example.com/c.png",
            StableImageKeyInterceptor.stableKey("https://tx-cdn.example.com/c.png?txtime=65000000&txsecret=1234abcd"),
        )
    }

    @Test
    fun `fragment is truncated when computing cache key`() {
        val url = "https://cdn.example.com/poster.jpg?w=400&t=12345#section"

        assertEquals(
            "https://cdn.example.com/poster.jpg?w=400",
            StableImageKeyInterceptor.stableKey(url),
        )
    }

    @Test
    fun `non-image proxy endpoint returns null`() {
        val url = "https://douban.gexuanyi.top/img.php?url=img1.doubanio.com/a.jpg&t=123"

        assertNull(StableImageKeyInterceptor.stableKey(url))
    }

    @Test
    fun `non-http schemes return null`() {
        assertNull(StableImageKeyInterceptor.stableKey("file:///storage/emulated/0/a.jpg?t=123"))
        assertNull(StableImageKeyInterceptor.stableKey("content://media/external/images/1.jpg?t=123"))
    }

    @Test
    fun `urls without query or volatile params return null`() {
        assertNull(StableImageKeyInterceptor.stableKey("https://image.tmdb.org/t/p/w780/abc.jpg"))
        assertNull(StableImageKeyInterceptor.stableKey("https://cdn.example.com/cover.webp?w=400"))
    }
}
