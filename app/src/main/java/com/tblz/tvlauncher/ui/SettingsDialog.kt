package com.tblz.tvlauncher.ui

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Window
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.tblz.tvlauncher.R
import com.tblz.tvlauncher.databinding.DialogSettingsBinding
import com.tblz.tvlauncher.engine.ConfigStore
import com.tblz.tvlauncher.engine.LauncherUpdateManager
import com.tblz.tvlauncher.engine.WavveEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsDialog(
    context: Context,
    private val onSettingsSaved: () -> Unit
) : Dialog(context) {

    private lateinit var binding: DialogSettingsBinding
    private var tvingLoginDialog: TvingLoginDialog? = null
    private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updateJob: Job? = null
    private var latestRelease: LauncherUpdateManager.Release? = null

    override fun onStop() {
        super.onStop()
        // HOME closes this dialog (MainActivity.onNewIntent); take the TVING login window with it,
        // otherwise it stayed on screen alone.
        tvingLoginDialog?.dismiss()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.75).toInt(),
            (context.resources.displayMetrics.heightPixels * 0.92).toInt()
        )

        loadCurrentValues()
        updateStatus()

        // One remote click selects the desired provider in the TVING page.
        val openTvingLogin = { provider: String? ->
            tvingLoginDialog = TvingLoginDialog(context, provider) {
                updateStatus()
                onSettingsSaved()
            }.also { it.show() }
        }
        binding.btnTvingLogin.setOnClickListener { openTvingLogin(null) }
        binding.btnTvingCj.setOnClickListener { openTvingLogin("CJ ONE") }
        binding.btnTvingPhoneLogin.setOnClickListener { openTvingLogin("네이버") }
        binding.btnTvingKakao.setOnClickListener { openTvingLogin("카카오") }
        binding.btnTvingApple.setOnClickListener { openTvingLogin("Apple") }

        binding.btnTvingLogout.setOnClickListener {
            ConfigStore.clearTvingSession()
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.CookieManager.getInstance().flush()
            updateStatus()
            Toast.makeText(context, "TVING 로그아웃되었습니다.", Toast.LENGTH_SHORT).show()
            onSettingsSaved()
        }

        // Wavve Login
        binding.btnWavveLogin.setOnClickListener {
            val id = binding.etWavveId.text.toString().trim()
            val pw = binding.etWavvePw.text.toString().trim()
            if (id.isEmpty() || pw.isEmpty()) {
                Toast.makeText(context, "Wavve 아이디와 비밀번호를 입력하세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            ConfigStore.wavveId = id
            ConfigStore.wavvePw = pw

            CoroutineScope(Dispatchers.Main).launch {
                val success = WavveEngine.login(id, pw)
                if (success) {
                    Toast.makeText(context, "Wavve 로그인 성공!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Wavve 로그인 실패: 계정 정보를 확인하세요.", Toast.LENGTH_LONG).show()
                }
                updateStatus()
                onSettingsSaved()
            }
        }

        binding.btnWavveLogout.setOnClickListener {
            ConfigStore.wavveAuthKey = ""
            ConfigStore.wavveDeviceId = ""
            ConfigStore.wavveId = ""
            ConfigStore.wavvePw = ""
            binding.etWavveId.setText("")
            binding.etWavvePw.setText("")
            updateStatus()
            Toast.makeText(context, "Wavve 로그아웃되었습니다.", Toast.LENGTH_SHORT).show()
            onSettingsSaved()
        }

        // [ 초기화 ] Action: Confirm and Clear all preferences
        binding.btnReset.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle("런처 설정 초기화")
                .setMessage("모든 계정 로그인 정보, 즐겨찾기, 홈 앱 바로가기 설정이 완전히 초기화됩니다. 계속할까요?")
                .setPositiveButton("초기화") { _, _ ->
                    ConfigStore.clearAll()
                    Toast.makeText(context, "런처 설정이 모두 초기화되었습니다.", Toast.LENGTH_SHORT).show()
                    onSettingsSaved()
                    dismiss()
                }
                .setNegativeButton("취소", null)
                .show()
        }

        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnSave.setOnClickListener { saveValues() }

        binding.tvAppVersion.text = "설치된 버전: v${LauncherUpdateManager.installedVersion(context)}"
        binding.btnUpdate.setOnClickListener {
            val release = latestRelease
            if (release != null && LauncherUpdateManager.isNewer(release, context)) {
                downloadAndInstall(release)
            } else {
                checkForUpdates()
            }
        }
        checkForUpdates()
    }

    private fun loadCurrentValues() {
        if (ConfigStore.bootMode == ConfigStore.BOOT_MODE_DIRECT_TV) {
            binding.rbBootDirect.isChecked = true
        } else {
            binding.rbBootHome.isChecked = true
        }

        binding.etWavveId.setText(ConfigStore.wavveId)
        binding.etWavvePw.setText(ConfigStore.wavvePw)
    }

    private fun updateStatus() {
        // TVING Status
        val isTvingLoggedIn = ConfigStore.isTvingSessionReady
        binding.btnTvingLogout.isVisible = isTvingLoggedIn
        if (isTvingLoggedIn) {
            binding.tvTvingStatus.text = "● 로그인됨"
            binding.tvTvingStatus.setTextColor(ContextCompat.getColor(context, R.color.primary))
        } else {
            binding.tvTvingStatus.text = "로그인 안됨"
            binding.tvTvingStatus.setTextColor(ContextCompat.getColor(context, R.color.text_dim))
        }

        // Wavve Status
        val isWavveLoggedIn = ConfigStore.wavveAuthKey.isNotEmpty()
        val hasWavveLoginData = isWavveLoggedIn || ConfigStore.wavveId.isNotEmpty() || ConfigStore.wavvePw.isNotEmpty()
        binding.btnWavveLogout.isVisible = hasWavveLoginData
        if (isWavveLoggedIn) {
            binding.tvWavveStatus.text = "● 로그인됨"
            binding.tvWavveStatus.setTextColor(ContextCompat.getColor(context, R.color.primary))
        } else if (hasWavveLoginData) {
            binding.tvWavveStatus.text = "저장 정보 있음"
            binding.tvWavveStatus.setTextColor(ContextCompat.getColor(context, R.color.text_dim))
        } else {
            binding.tvWavveStatus.text = "로그인 안됨"
            binding.tvWavveStatus.setTextColor(ContextCompat.getColor(context, R.color.text_dim))
        }
    }

    private fun saveValues() {
        ConfigStore.bootMode = if (binding.rbBootDirect.isChecked) {
            ConfigStore.BOOT_MODE_DIRECT_TV
        } else {
            ConfigStore.BOOT_MODE_HOME
        }

        ConfigStore.wavveId = binding.etWavveId.text.toString().trim()
        ConfigStore.wavvePw = binding.etWavvePw.text.toString().trim()

        Toast.makeText(context, "설정이 저장되었습니다.", Toast.LENGTH_SHORT).show()
        onSettingsSaved()
        dismiss()
    }

    private fun checkForUpdates() {
        if (updateJob?.isActive == true) return
        latestRelease = null
        binding.btnUpdate.isEnabled = false
        binding.btnUpdate.text = "버전 확인 중..."
        binding.tvUpdateStatus.text = "GitHub 최신 버전을 확인하고 있습니다."
        updateJob = updateScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { LauncherUpdateManager.latestRelease() }
                latestRelease = release
                val installed = LauncherUpdateManager.installedVersion(context)
                if (LauncherUpdateManager.isNewer(release, context)) {
                    binding.tvUpdateStatus.text = "새 버전 v${release.version} 사용 가능 (현재 v$installed)"
                    binding.btnUpdate.text = "v${release.version} 다운로드 및 설치"
                } else {
                    binding.tvUpdateStatus.text = "최신 버전입니다 (GitHub v${release.version})"
                    binding.btnUpdate.text = "최신 버전 다시 확인"
                }
            } catch (_: Exception) {
                binding.tvUpdateStatus.text = "최신 버전을 확인하지 못했습니다. 네트워크를 확인해 주세요."
                binding.btnUpdate.text = "다시 확인"
            } finally {
                binding.btnUpdate.isEnabled = true
            }
        }
    }

    private fun downloadAndInstall(release: LauncherUpdateManager.Release) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            binding.tvUpdateStatus.text = "업데이트 설치 권한을 허용한 뒤 다시 눌러 주세요."
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }

        binding.btnUpdate.isEnabled = false
        binding.btnUpdate.text = "다운로드 중..."
        binding.tvUpdateStatus.text = "GitHub에서 v${release.version} APK를 확인하고 있습니다."
        updateJob = updateScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { LauncherUpdateManager.downloadAndVerify(context, release) }
                val installer = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(LauncherUpdateManager.installUri(context, apk), "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installer)
                binding.tvUpdateStatus.text = "Android 설치 화면에서 업데이트를 완료해 주세요."
                binding.btnUpdate.text = "설치 화면 열림"
            } catch (_: Exception) {
                binding.tvUpdateStatus.text = "다운로드 또는 검증에 실패했습니다. 다시 시도해 주세요."
                binding.btnUpdate.text = "다시 다운로드"
                binding.btnUpdate.isEnabled = true
            }
        }
    }
}
