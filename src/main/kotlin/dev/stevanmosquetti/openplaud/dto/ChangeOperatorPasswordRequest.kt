package dev.stevanmosquetti.openplaud.dto

import jakarta.validation.constraints.NotBlank

data class ChangeOperatorPasswordRequest(
    @NotBlank
    val user: String,

    @NotBlank
    val currentPassword: String,

    @NotBlank
    val newPassword: String,
)
