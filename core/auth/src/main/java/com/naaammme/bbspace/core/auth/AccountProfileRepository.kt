package com.naaammme.bbspace.core.auth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.model.User
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 账号资料编辑仓库（对应官方 /x/member/app/... 接口，昵称走 V1）。
 */
@Singleton
class AccountProfileRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val restClient: BiliRestClient,
    private val authStore: AuthStore,
    private val authRepository: AuthRepository,
    private val restParamBuilder: BiliRestParamBuilder
) {
    companion object {
        private const val NICK_FREE_ENDPOINT = "/x/member/app/nickfree"
        private const val UPDATE_NAME_ENDPOINT = "/x/member/app/uname/update"
        private const val UPDATE_SIGN_ENDPOINT = "/x/member/app/sign/update"
        private const val UPDATE_SEX_ENDPOINT = "/x/member/app/sex/update"
        private const val UPDATE_BIRTHDAY_ENDPOINT = "/x/member/app/birthday/update"
        private const val UPDATE_FACE_ENDPOINT = "/x/member/app/face/update"
        private const val AVATAR_MAX_DIMENSION = 500
        private const val AVATAR_JPEG_QUALITY = 100
        private const val AVATAR_CONTENT_TYPE = "application/octet-stream"
    }

    suspend fun isNickFree(): Result<Boolean> = request {
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}$NICK_FREE_ENDPOINT",
            params = appParams()
        )
        json.optJSONObject("data")?.optBoolean("nick_free", false) ?: false
    }

    suspend fun updateName(current: User, name: String): Result<User> = request {
        val json = postProfileUpdate(UPDATE_NAME_ENDPOINT, "uname" to name)
        val resolvedName = json.optJSONObject("data")
            ?.takeUnless { it.isNull("name") }
            ?.optString("name")
            ?.takeIf(String::isNotBlank)
            ?: name
        current.copy(name = resolvedName).also(authStore::saveUserInfo)
    }

    suspend fun updateSignature(current: User, sign: String): Result<User> = request {
        postProfileUpdate(UPDATE_SIGN_ENDPOINT, "user_sign" to sign)
        current.copy(sign = sign).also(authStore::saveUserInfo)
    }

    suspend fun updateSex(current: User, sex: Int): Result<User> = request {
        postProfileUpdate(UPDATE_SEX_ENDPOINT, "sex" to sex.toString())
        current.copy(sex = sex).also(authStore::saveUserInfo)
    }

    suspend fun updateBirthday(current: User, birthday: String): Result<User> = request {
        postProfileUpdate(UPDATE_BIRTHDAY_ENDPOINT, "birthday" to birthday)
        current.copy(birthday = birthday).also(authStore::saveUserInfo)
    }

    suspend fun updateAvatar(current: User, imageUri: Uri): Result<User> = request {
        val bytes = encodeAvatar(imageUri)
        val json = restClient.postSignedMultipart(
            url = "${BiliConstants.BASE_URL_API}$UPDATE_FACE_ENDPOINT",
            query = appParams(),
            partName = "face",
            filename = "face.jpg",
            bytes = bytes,
            contentType = AVATAR_CONTENT_TYPE
        )
        val newAvatar = if (json.isNull("data")) "" else json.optString("data").trim()
        if (newAvatar.isNotBlank()) {
            current.copy(avatar = newAvatar).also(authStore::saveUserInfo)
        } else {
            authStore.getSavedCredential()
                ?.let { authRepository.fetchMyInfo(it).getOrNull() }
                ?: current
        }
    }

    private suspend fun postProfileUpdate(endpoint: String, field: Pair<String, String>): JSONObject {
        return restClient.postSigned(
            url = "${BiliConstants.BASE_URL_API}$endpoint",
            params = appParams() + field
        )
    }

    private fun appParams(): Map<String, String> {
        val accessKey = authStore.accessToken
        check(accessKey.isNotBlank()) { "请先登录" }
        return restParamBuilder.app(System.currentTimeMillis() / 1000, accessKey)
    }

    private suspend fun encodeAvatar(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(computeSampleSize(info.size.width, info.size.height))
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsStream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("无法读取图片")
            boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw IllegalArgumentException("无法解码图片")
            }
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
            }
            val decodeStream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("无法读取图片")
            decodeStream.use { BitmapFactory.decodeStream(it, null, decodeOptions) }
                ?: throw IllegalArgumentException("无法解码图片")
        }
        try {
            ByteArrayOutputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, AVATAR_JPEG_QUALITY, out)) {
                    throw IllegalStateException("图片压缩失败")
                }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun computeSampleSize(width: Int, height: Int): Int {
        var sampleSize = 1
        var w = width
        var h = height
        while (w > AVATAR_MAX_DIMENSION || h > AVATAR_MAX_DIMENSION) {
            w /= 2
            h /= 2
            sampleSize *= 2
        }
        return sampleSize
    }

    private suspend fun <T> request(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
