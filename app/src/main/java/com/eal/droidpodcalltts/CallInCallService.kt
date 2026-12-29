package com.eal.droidpodcalltts

import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 기본 전화 앱(ROLE_DIALER)으로 등록됐을 때 시스템 Telecom 에 바인딩되는 InCallService.
 *
 * ★ 핵심 원리
 *  - 발신 중(Call.STATE_DIALING)이나 벨이 울리는 중(Call.STATE_RINGING)에는 절대 TTS 를 시작하지 않는다.
 *  - 오직 Call.STATE_ACTIVE(상대방이 실제로 수화기를 든 순간)일 때만 CallTtsService 에 신호를 보낸다.
 *  - Call.STATE_DISCONNECTED 가 되면 즉시 CallTtsService 에 통화 종료 신호를 보내고 InCallActivity 를 닫는다.
 *
 * CallTtsService 와는 같은 앱 프로세스 안의 싱글턴 리스너(ttsListeners)로 통신하고,
 * InCallActivity 는 uiListeners 로 상태 변화를 받아 화면을 갱신한다.
 */
class CallInCallService : InCallService() {

    /** CallTtsService 로 전달되는 통화 이벤트 */
    interface Listener {
        fun onCallActive(number: String)
        fun onCallEnded(number: String)
    }

    /** InCallActivity 로 전달되는 UI 갱신 이벤트 */
    interface UiListener {
        fun onCallUiChanged(state: Int, number: String)
        fun onCallFinished()
    }

    private val callbacks = HashMap<Call, Call.Callback>()
    private var currentCall: Call? = null
    private var speakerOn = false
    private val activeNotified = HashSet<Call>()
    private val endedNotified = HashSet<Call>()

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.d(TAG, "CallInCallService 생성 (기본 전화 앱 InCallService 연결)")
    }

    override fun onDestroy() {
        for ((call, cb) in callbacks) {
            try {
                call.unregisterCallback(cb)
            } catch (e: Exception) {
                // 무시
            }
        }
        callbacks.clear()
        currentCall = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // 통화 추가/제거
    // ---------------------------------------------------------------------

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val callback = object : Call.Callback() {
            override fun onStateChanged(c: Call, state: Int) {
                handleStateChanged(c, state)
            }
        }
        call.registerCallback(callback)
        callbacks[call] = callback
        currentCall = call

        val state = call.state
        val number = numberOrEmpty(call)
        Log.d(TAG, "onCallAdded: state=$state, number=$number")

        // STATE_DIALING / STATE_RINGING 에서는 절대 TTS 를 시작하지 않는다.
        if (state == Call.STATE_ACTIVE) {
            notifyActive(call)
        }
        notifyUiChanged(state, number)
        showInCallActivity()
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        val cb = callbacks.remove(call)
        if (cb != null) {
            try {
                call.unregisterCallback(cb)
            } catch (e: Exception) {
                // 무시
            }
        }
        if (currentCall === call) {
            currentCall = callbacks.keys.firstOrNull()
        }
        notifyEnded(call)

        val remaining = currentCall
        if (remaining != null) {
            notifyUiChanged(remaining.state, numberOrEmpty(remaining))
        } else {
            notifyUiFinished()
        }
    }

    private fun handleStateChanged(call: Call, state: Int) {
        val number = numberOrEmpty(call)
        Log.d(TAG, "onStateChanged: state=$state, number=$number")
        when (state) {
            Call.STATE_DIALING -> {
                // 발신 중(상대방이 아직 받지 않음) — TTS 시작 금지
                notifyUiChanged(state, number)
            }
            Call.STATE_RINGING -> {
                // 벨이 울리는 중(수신) — TTS 시작 금지
                notifyUiChanged(state, number)
            }
            Call.STATE_ACTIVE -> {
                // ★ 상대방이 실제로 받은 순간에만 TTS 시작 신호를 보낸다.
                notifyActive(call)
                notifyUiChanged(state, number)
            }
            Call.STATE_DISCONNECTED -> {
                // 통화 종료 → 즉시 CallTtsService 에 알리고 통화 화면을 닫는다.
                notifyEnded(call)
                notifyUiChanged(state, number)
                val otherLiveCall = callbacks.keys.firstOrNull {
                    it !== call && it.state != Call.STATE_DISCONNECTED && it.state != Call.STATE_DISCONNECTING
                }
                if (otherLiveCall == null) {
                    notifyUiFinished()
                }
            }
            else -> notifyUiChanged(state, number)
        }
    }

    private fun notifyActive(call: Call) {
        if (!activeNotified.add(call)) return
        val number = numberOrEmpty(call)
        for (listener in ttsListeners) {
            try {
                listener.onCallActive(number)
            } catch (e: Exception) {
                Log.w(TAG, "onCallActive 전달 실패: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun notifyEnded(call: Call) {
        activeNotified.remove(call)
        if (!endedNotified.add(call)) return
        val number = numberOrEmpty(call)
        for (listener in ttsListeners) {
            try {
                listener.onCallEnded(number)
            } catch (e: Exception) {
                Log.w(TAG, "onCallEnded 전달 실패: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun notifyUiChanged(state: Int, number: String) {
        for (listener in uiListeners) {
            try {
                listener.onCallUiChanged(state, number)
            } catch (e: Exception) {
                Log.w(TAG, "onCallUiChanged 전달 실패: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun notifyUiFinished() {
        for (listener in uiListeners) {
            try {
                listener.onCallFinished()
            } catch (e: Exception) {
                Log.w(TAG, "onCallFinished 전달 실패: ${e.javaClass.simpleName}")
            }
        }
    }

    // ---------------------------------------------------------------------
    // 오디오 라우팅 상태 (스피커 토글 표시용)
    // ---------------------------------------------------------------------

    @Deprecated("Deprecated in Java")
    override fun onCallAudioStateChanged(state: CallAudioState?) {
        super.onCallAudioStateChanged(state)
        if (state == null) return
        speakerOn = state.route == CallAudioState.ROUTE_SPEAKER
        val call = currentCall
        if (call != null) {
            notifyUiChanged(call.state, numberOrEmpty(call))
        }
    }

    // ---------------------------------------------------------------------
    // 통화 화면 표시
    // ---------------------------------------------------------------------

    private fun showInCallActivity() {
        try {
            val intent = Intent(this, InCallActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "InCallActivity 표시 실패: ${e.javaClass.simpleName} ${e.message ?: ""}")
        }
    }

    companion object {
        private const val TAG = "CallInCallService"

        @Volatile
        private var instance: CallInCallService? = null

        private val ttsListeners = CopyOnWriteArraySet<Listener>()
        private val uiListeners = CopyOnWriteArraySet<UiListener>()

        fun addListener(listener: Listener) {
            ttsListeners.add(listener)
        }

        fun removeListener(listener: Listener) {
            ttsListeners.remove(listener)
        }

        fun addUiListener(listener: UiListener) {
            uiListeners.add(listener)
        }

        fun removeUiListener(listener: UiListener) {
            uiListeners.remove(listener)
        }

        fun isConnected(): Boolean = instance != null

        fun currentState(): Int? = instance?.currentCall?.state

        fun currentNumber(): String {
            val call = instance?.currentCall ?: return ""
            return numberOrEmpty(call)
        }

        fun isSpeakerOn(): Boolean = instance?.speakerOn ?: false

        /** 수신 중(벨 울림) 통화를 받는다. */
        fun answerCurrentCall(): Boolean {
            val service = instance ?: return false
            val call = service.currentCall ?: return false
            if (call.state != Call.STATE_RINGING) return false
            return try {
                call.answer(0) // VideoProfile.STATE_AUDIO_ONLY = 0
                Log.d(TAG, "전화 받기 요청: ${numberOrEmpty(call)}")
                true
            } catch (e: Exception) {
                Log.w(TAG, "전화 받기 실패: ${e.javaClass.simpleName} ${e.message ?: ""}")
                false
            }
        }

        /** 사용자가 [통화 종료] 버튼을 눌렀을 때 — 수신 중이면 거절, 통화 중이면 종료. */
        fun endCurrentCall(): Boolean {
            val service = instance ?: return false
            val call = service.currentCall ?: return false
            return try {
                if (call.state == Call.STATE_RINGING) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        call.reject(false, null)
                        Log.d(TAG, "수신 거절 요청: ${numberOrEmpty(call)}")
                    } else {
                        // API 26~27: 단일 인자 reject(boolean) 오버로드가 SDK 34에서 사라져 disconnect 로 대체한다.
                        call.disconnect()
                        Log.d(TAG, "수신 통화 종료 요청(구버전): ${numberOrEmpty(call)}")
                    }
                } else {
                    call.disconnect()
                    Log.d(TAG, "통화 종료 요청: ${numberOrEmpty(call)}")
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "통화 종료 실패: ${e.javaClass.simpleName} ${e.message ?: ""}")
                false
            }
        }

        /**
         * TTS 낭독 반복이 끝난 뒤 자동 선종료할 때 CallTtsService 가 호출하는 헬퍼.
         * InCallService 에 연결된 현재 통화를 Call.disconnect() 로 깔끔하게 끊는다.
         */
        fun disconnectActiveCall(): Boolean {
            val service = instance ?: return false
            val call = service.currentCall ?: return false
            if (call.state == Call.STATE_DISCONNECTED || call.state == Call.STATE_DISCONNECTING) return false
            return try {
                call.disconnect()
                Log.d(TAG, "disconnectActiveCall 요청: ${numberOrEmpty(call)}")
                true
            } catch (e: Exception) {
                Log.w(TAG, "disconnectActiveCall 실패: ${e.javaClass.simpleName} ${e.message ?: ""}")
                false
            }
        }

        /** 스피커폰 ↔ 수화기 라우팅을 토글한다. */
        fun toggleSpeaker(): Boolean {
            val service = instance ?: return false
            val nextRoute = if (service.speakerOn) {
                CallAudioState.ROUTE_EARPIECE
            } else {
                CallAudioState.ROUTE_SPEAKER
            }
            return try {
                service.setAudioRoute(nextRoute)
                service.speakerOn = nextRoute == CallAudioState.ROUTE_SPEAKER
                true
            } catch (e: Exception) {
                Log.w(TAG, "스피커 라우팅 전환 실패: ${e.javaClass.simpleName} ${e.message ?: ""}")
                false
            }
        }

        private fun numberOrEmpty(call: Call): String {
            return try {
                val details = call.details
                val handle = details?.handle
                val raw = handle?.schemeSpecificPart ?: handle?.lastPathSegment ?: ""
                CallParams.normalizeNumber(raw)
            } catch (e: Exception) {
                ""
            }
        }
    }
}
