package com.saki.videocut.enhance

/**
 * 增强管线的统一异常。
 * message 一律是中文，可以直接展示给用户；code 预留给调用方做分支判断。
 */
class EnhanceException(message: String, val code: Int = -1) : Exception(message)
