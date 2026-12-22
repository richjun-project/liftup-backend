package com.richjun.liftupai.global.exception

class ResourceNotFoundException(message: String) : RuntimeException(message)

class DuplicateResourceException(message: String) : RuntimeException(message)

class InvalidCredentialsException(message: String) : RuntimeException(message)

class UnauthorizedException(message: String) : RuntimeException(message)

class BadRequestException(message: String) : RuntimeException(message)

/** 기기 식별자로 쓸 수 없는 값(안드로이드 Build.ID) — 앱이 구분할 수 있게 따로 둔다(AUTH004) */
class UnsupportedDeviceIdException(message: String) : RuntimeException(message)

class CustomException(val errorCode: ErrorCode, message: String) : RuntimeException(message)

enum class ErrorCode {
    BAD_REQUEST,
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    INTERNAL_SERVER_ERROR
}