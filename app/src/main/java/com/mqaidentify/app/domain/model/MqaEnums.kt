package com.mqaidentify.app.domain.model

enum class MqaType(val displayName: String) {
    NONE("Kein MQA"),
    MQA("MQA"),
    MQA_STUDIO("MQA Studio")
}

enum class DetectionMethod(val displayName: String) {
    TAG("Tag"),
    SYNC_WORD("Sync-Word"),
    TAG_AND_SYNC_WORD("Tag + Sync-Word")
}
