package io.legado.app.ui.character

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.viewModels
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogCharacterMapBinding
import io.legado.app.help.ai.MapEventAnalyzer
import io.legado.app.model.ReadBook
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.gone
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import org.json.JSONObject

/**
 * 地图推演：把最近章节概括成战事图层，注入 fftdsh.com/map 的现成沙盘展示。
 */
class CharacterMapDialog() : BaseDialogFragment(R.layout.dialog_character_map) {

    constructor(bookUrl: String) : this() {
        arguments = Bundle().apply {
            putString("book_url", bookUrl)
        }
    }

    private val viewModel by viewModels<CharacterMapViewModel>()
    private val binding by viewBinding(DialogCharacterMapBinding::bind)

    private var bookUrl = ""
    private var layer: MapEventAnalyzer.MapLayer? = null
    private var seedInjected = false
    private var generatedText = ""

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        bookUrl = arguments?.getString("book_url").orEmpty()
        binding.tvRefresh.setOnClickListener { load(force = true) }
        binding.tvClose.setOnClickListener { dismiss() }
        if (bookUrl.isEmpty()) {
            toastOnUi(R.string.character_graph_empty)
            dismiss()
            return
        }
        setupWebView()
        load(force = false)
    }

    private fun load(force: Boolean) {
        val chapter = ReadBook.durChapterIndex
        binding.tvPlaceholder.setText(R.string.map_generating)
        binding.tvPlaceholder.visible()
        binding.tvRefresh.isEnabled = false
        viewModel.loadOrGenerate(
            bookUrl = bookUrl,
            currentChapter = chapter,
            force = force,
            onSuccess = { result ->
                if (!isAdded) return@loadOrGenerate
                binding.tvRefresh.isEnabled = true
                layer = result
                generatedText = getString(
                    R.string.map_generated,
                    result.startChapterIndex + 1,
                    result.endChapterIndex + 1,
                    result.summary
                )
                binding.tvProgress.text = generatedText
                openMap(result)
            },
            onError = { e ->
                if (!isAdded) return@loadOrGenerate
                binding.tvRefresh.isEnabled = true
                binding.tvPlaceholder.gone()
                binding.tvProgress.text = getString(
                    R.string.map_failed, e.localizedMessage ?: "ERROR"
                )
            }
        )
    }

    private fun openMap(result: MapEventAnalyzer.MapLayer) {
        seedInjected = false
        binding.tvPlaceholder.gone()
        binding.webView.loadUrl("https://fftdsh.com/map/#p=${result.projectId}")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        with(binding.webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = false
        }
        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (!seedInjected && url.contains("fftdsh.com/map") && layer != null) {
                    seedInjected = true
                    view.evaluateJavascript(seedScript(), null)
                    if (generatedText.isNotEmpty()) binding.tvProgress.text = generatedText
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    binding.tvProgress.text = getString(R.string.map_web_failed)
                }
            }
        }
        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (!seedInjected && newProgress < 100) {
                    binding.tvProgress.text = getString(R.string.map_loading, newProgress)
                }
            }
        }
    }

    /**
     * 把战事图层写入 map3d 站点自己的 IndexedDB，并指向该图层后刷新页面；
     * 刷新后站点会按常规流程加载图层，时间轴与图层切换都可直接使用。
     */
    private fun seedScript(): String {
        val result = layer ?: return "void 0"
        val layerId = "legado-" + MD5Utils.md5Encode16(
            "$bookUrl#${result.startChapterIndex}-${result.endChapterIndex}"
        )
        val record = JSONObject().apply {
            put("id", layerId)
            put("name", result.layerName)
            put("projectId", result.projectId)
            put("data", JSONObject(result.campaignJson))
            put("updatedAt", System.currentTimeMillis())
        }.toString()
        val recordJs = JSONObject.quote(record)
        val projectJs = JSONObject.quote(result.projectId)
        val layerJs = JSONObject.quote(layerId)
        return """
(function () {
  try {
    var record = JSON.parse($recordJs);
    var project = $projectJs;
    var layerId = $layerJs;
    function openDb(version) {
      return new Promise(function (resolve, reject) {
        var req = version ? indexedDB.open('map3d', version) : indexedDB.open('map3d');
        req.onupgradeneeded = function () {
          var db = req.result;
          ['projects', 'assets', 'campaigns'].forEach(function (s) {
            if (!db.objectStoreNames.contains(s)) db.createObjectStore(s, { keyPath: 'id' });
          });
        };
        req.onsuccess = function () { resolve(req.result); };
        req.onerror = function () { reject(req.error); };
      });
    }
    function ensureStores(db) {
      if (db.objectStoreNames.contains('campaigns')) return Promise.resolve(db);
      var next = db.version + 1;
      db.close();
      return openDb(next);
    }
    openDb().then(ensureStores).then(function (db) {
      return new Promise(function (resolve, reject) {
        var tx = db.transaction('campaigns', 'readwrite');
        tx.objectStore('campaigns').put(record);
        tx.oncomplete = function () { db.close(); resolve(); };
        tx.onerror = function () { db.close(); reject(tx.error); };
        tx.onabort = function () { db.close(); reject(tx.error); };
      });
    }).then(function () {
      localStorage.setItem('map3d:campaign-layer:' + project, layerId);
      location.reload();
    }).catch(function (e) { console.error('legado map seed failed', e); });
  } catch (e) { console.error('legado map seed failed', e); }
})();
""".trimIndent()
    }

    override fun onDestroyView() {
        runCatching {
            binding.webView.stopLoading()
            (binding.webView.parent as? ViewGroup)?.removeView(binding.webView)
            binding.webView.destroy()
        }
        super.onDestroyView()
    }
}
