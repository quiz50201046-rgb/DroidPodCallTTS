package com.eal.droidpodcalltts

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.telecom.Call
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 기본 전화 앱(ROLE_DIALER)으로 등록됐을 때 표시되는 통화 화면(InCall UI).
 *
 * 상대방 번호와 상태 텍스트(발신 중 / 수신 중 / 통화 연결됨(ACTIVE) / 종료됨),
 * 받기(수신 중일 때) · 스피커 토글 · 통화 종료 버튼을 제공한다.
 * 잠금 화면 위에서도 표시되며(singleTask, showWhenLocked, turnScreenOn) 전원을 켠다.
 */
class InCallActivity : AppCompatActivity(), CallInCallService.UiListener {

    private lateinit var tvCallNumber: TextView
    private lateinit var tvCallState: TextView
    private lateinit var btnAnswer: Button
    private lateinit var btnSpeaker: Button
    private lateinit var btnEndCall: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 잠금 화면 위 표시 + 화면 켜기
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContentView(R.layout.activity_in_call)

        tvCallNumber = findViewById(R.id.tvCallNumber)
        tvCallState = findViewById(R.id.tvCallState)
        btnAnswer = findViewById(R.id.btnAnswer)
        btnSpeaker = findViewById(R.id.btnSpeaker)
        btnEndCall = findViewById(R.id.btnEndCall)

        btnAnswer.setOnClickListener {
            CallInCallService.answerCurrentCall()
            refreshUi()
        }
        btnSpeaker.setOnClickListener {
            CallInCallService.toggleSpeaker()
            refreshUi()
        }
        btnEndCall.setOnClickListener {
            CallInCallService.endCurrentCall()
            refreshUi()
        }

        refreshUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshUi()
    }

    override fun onStart() {
        super.onStart()
        CallInCallService.addUiListener(this)
        refreshUi()
    }

    override fun onStop() {
        CallInCallService.removeUiListener(this)
        super.onStop()
    }

    override fun onCallUiChanged(state: Int, number: String) {
        runOnUiThread { refreshUi() }
    }

    override fun onCallFinished() {
        runOnUiThread {
            refreshUi()
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 통화 중에는 뒤로가기로 화면을 닫지 않고 홈으로 보낸다(통화는 유지).
        val state = CallInCallService.currentState()
        if (state != null && state != Call.STATE_DISCONNECTED) {
            moveTaskToBack(true)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun refreshUi() {
        val state = CallInCallService.currentState()
        if (state == null) {
            tvCallNumber.text = getString(R.string.incall_unknown_number)
            tvCallState.text = getString(R.string.incall_state_ended)
            btnAnswer.visibility = View.GONE
            btnEndCall.isEnabled = false
            btnSpeaker.isEnabled = false
            return
        }

        val number = CallInCallService.currentNumber()
        tvCallNumber.text = if (number.isEmpty()) getString(R.string.incall_unknown_number) else number
        tvCallState.text = getString(stateLabelRes(state))
        btnAnswer.visibility = if (state == Call.STATE_RINGING) View.VISIBLE else View.GONE
        btnEndCall.isEnabled = state != Call.STATE_DISCONNECTED && state != Call.STATE_DISCONNECTING
        btnSpeaker.isEnabled = state != Call.STATE_DISCONNECTED && state != Call.STATE_DISCONNECTING
        btnSpeaker.text = if (CallInCallService.isSpeakerOn()) {
            getString(R.string.incall_speaker_on)
        } else {
            getString(R.string.incall_speaker_off)
        }
    }

    private fun stateLabelRes(state: Int): Int = when (state) {
        Call.STATE_DIALING -> R.string.incall_state_dialing
        Call.STATE_RINGING -> R.string.incall_state_ringing
        Call.STATE_ACTIVE -> R.string.incall_state_active
        Call.STATE_HOLDING -> R.string.incall_state_holding
        Call.STATE_DISCONNECTING -> R.string.incall_state_disconnecting
        Call.STATE_DISCONNECTED -> R.string.incall_state_ended
        else -> R.string.incall_state_other
    }
}
