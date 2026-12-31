package com.naaammme.bbspace.core.model

/**
 * 登录凭证
 */
data class LoginCredential(
    val mid: Long,                    // 用户 ID
    val accessToken: String,          // 访问令牌
    val refreshToken: String,         // 刷新令牌
    val expiresIn: Long,              // 过期时间（秒）
    val cookies: List<Cookie>         // Cookie 列表
)

/**
 * Cookie 数据
 */
data class Cookie(
    val name: String,
    val value: String,
    val httpOnly: Boolean,
    val expires: Long,
    val secure: Boolean
)
