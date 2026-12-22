package com.richjun.liftupai.global.exception

class ResourceNotFoundException(message: String) : RuntimeException(message)

class DuplicateResourceException(message: String) : RuntimeException(message)

class InvalidCredentialsException(message: String) : RuntimeException(message)

class UnauthorizedException(message: String) : RuntimeException(message)

class BadRequestException(message: String) : RuntimeException(message)

/** 기기 식별자로 쓸 수 없는 값(안드로이드 Build.ID) — 앱이 구분할 수 있게 따로 둔다(AUTH004) */
class UnsupportedDeviceIdException(message: String) : RuntimeException(message)

/** 저장할 수 없는 무게·횟수([com.richjun.liftupai.domain.workout.util.SetValueRules]) */
class InvalidSetValueException : RuntimeException("invalid set value")

/** 식단 사진 분석 실패(이미지·AI) — 아무것도 저장하지 않는다 */
class MealAnalysisFailedException : RuntimeException("meal analysis failed")

class CustomException(val errorCode: ErrorCode, message: String) : RuntimeException(message)

enum class ErrorCode {
    BAD_REQUEST,
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    INTERNAL_SERVER_ERROR
}