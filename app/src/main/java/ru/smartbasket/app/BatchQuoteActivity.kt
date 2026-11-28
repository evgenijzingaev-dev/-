package ru.smartbasket.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class BatchQuoteActivity:Activity(){
    private data class Need(val key:String,val name:String,val unit:String,val amount:Long)
    private data class Quote(val need:Need,val offers:List<VisibleOffer>,val missing:String="")
    private lateinit var web:WebView
    private lateinit var status:TextView
    private lateinit var start:Button
    private lateinit var skip:Button
    private val handler=Handler(Looper.getMainLooper())
    private val needs=mutableListOf<Need>()
    private val quotes=mutableListOf<Quote>()
    private var index=0
    private var running=false
    private var generation=0
    private var expected=""
    private var reading=false
    private var lastOffers=emptyList<VisibleOffer>()
    private var firstMatchAt=0L
    private var deadline=0L
    private var catalogReady=false
    private val addressHint="Выбери адрес доставки на сайте, затем нажми «Подобрать товары». Цены и наличие окончательно проверяются в магазине."
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        try {
            val arr=JSONArray(intent.getStringExtra("needs")?:"[]")
            for(i in 0 until minOf(arr.length(),100)){
                val o=arr.getJSONObject(i)
                val n=Need(o.getString("key"),o.getString("name"),o.getString("unit"),o.getLong("amount"))
                if(n.amount in 1..10_000_000&&n.unit in listOf("г","мл","шт"))needs.add(n)
            }
        }catch(_:Exception){finish();return}
        if(needs.isEmpty()){finish();return}
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(244,247,244))}
        status=TextView(this).apply{setPadding(dp(12),dp(10),dp(12),dp(10));textSize=16f;text=addressHint}
        layout.addView(status)
        val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        start=Button(this).apply{text="Подобрать товары";isAllCaps=false;setOnClickListener{if(!running&&!reading)begin()}}
        skip=Button(this).apply{text="Остановить";isAllCaps=false;isEnabled=false;setOnClickListener{if(running)halt("Подбор остановлен.")}}
        row.addView(start,LinearLayout.LayoutParams(0,dp(54),2f))
        row.addView(skip,LinearLayout.LayoutParams(0,dp(54),1f))
        layout.addView(row)
        web=WebView(this)
        web.settings.apply{javaScriptEnabled=true;domStorageEnabled=true;allowFileAccess=false;allowContentAccess=false;mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW;setSupportMultipleWindows(false);javaScriptCanOpenWindowsAutomatically=false}
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false)
        web.webChromeClient=WebChromeClient()
        web.webViewClient=object:WebViewClient(){
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean{
                if(!request.isForMainFrame)return false
                if(officialStoreUrl(request.url))return false
                status.text="Внешняя ссылка заблокирована."
                return true
            }
            override fun onPageFinished(view:WebView,url:String){
                CookieManager.getInstance().flush()
                if(samePage(url,ROOT))catalogReady=true
            }
            override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,errorResponse:WebResourceResponse){
                if(request.isForMainFrame&&errorResponse.statusCode in listOf(403,429))halt("Витрина ограничила доступ. Подбор остановлен.")
            }
            override fun onReceivedSslError(view:WebView,handler:SslErrorHandler,error:SslError){
                handler.cancel();halt("Ошибка защищённого соединения. Не продолжай вход.")
            }
        }
        layout.addView(web,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(layout)
        web.loadUrl("https://5ka.ru/catalog/")
    }

    private companion object {
        const val ROOT="https://5ka.ru/catalog/"
        const val SHELF_WAIT=12_000L
        const val BATCH_WAIT=65_000L
    }
    private fun samePage(a:String,b:String):Boolean {
        val x=Uri.parse(a);val y=Uri.parse(b)
        return officialStoreUrl(x)&&x.host in listOf("5ka.ru","www.5ka.ru")&&
            x.path.orEmpty().trimEnd('/')==y.path.orEmpty().trimEnd('/')&&x.encodedQuery==null
    }
    private fun begin(){
        if(!catalogReady||!samePage(web.url.orEmpty(),ROOT)){
            status.text="Открой каталог и выбери адрес доставки. Если сайт показывает проверку, сначала пройди её на витрине."
            return
        }
        reading=true
        val g=generation
        web.evaluateJavascript(pageGate){raw->
            if(g!=generation||isFinishing||isDestroyed)return@evaluateJavascript
            reading=false
            when {
                raw=="\"blocked\"" -> halt("Сайт запросил проверку. Автоматический подбор остановлен.")
                raw=="\"address\"" -> status.text=addressHint
                raw=="\"ready\"" && samePage(web.url.orEmpty(),ROOT) -> {
                    running=true;start.isEnabled=false;skip.isEnabled=true;index=0;quotes.clear()
                    deadline=android.os.SystemClock.elapsedRealtime()+BATCH_WAIT
                    next()
                }
                else -> status.text=addressHint
            }
        }
    }
    private fun halt(message:String){
        running=false;generation++;handler.removeCallbacksAndMessages(null);reading=false
        start.isEnabled=true;skip.isEnabled=false;status.text=message+" Корзина не изменена."
    }
    private fun next(){
        generation++;handler.removeCallbacksAndMessages(null);reading=false
        var target:String?=null
        while(index<needs.size&&target==null){
            val n=needs[index]
            val timedOut=android.os.SystemClock.elapsedRealtime()>=deadline
            target=if(timedOut)null else quickStoreCategory(n.name)
            if(target==null){quotes.add(Quote(n,emptyList(),if(timedOut)"истекло время быстрого подбора" else "нет подходящего раздела; найди на сайте вручную"));index++}
        }
        if(index>=needs.size){running=false;start.isEnabled=true;skip.isEnabled=false;review();return}
        expected=checkNotNull(target)
        lastOffers=emptyList();firstMatchAt=0L
        status.text="Подбор ${index+1}/${needs.size} · ${needs[index].name}"
        val g=generation
        if(!samePage(web.url.orEmpty(),expected))web.loadUrl(expected)
        val end=minOf(deadline,android.os.SystemClock.elapsedRealtime()+SHELF_WAIT)
        handler.postDelayed({if(running&&generation==g)halt("Витрина не ответила вовремя.")},(end-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)+3000L)
        poll(g,end,900)
    }
    private fun poll(g:Int,end:Long,delay:Long){
        handler.postDelayed({if(running&&generation==g)read(g,end)},delay)
    }
    private fun read(g:Int,end:Long){
        if(reading||!running||generation!=g)return
        reading=true
        val n=needs[index]
        // Inspect the visible site status before collecting any offer or changing pages.
        web.evaluateJavascript(pageGate){gate->
            if(!running||generation!=g||isFinishing||isDestroyed)return@evaluateJavascript
            reading=false
            val now=android.os.SystemClock.elapsedRealtime()
            if(gate=="\"blocked\""){halt("Сайт запросил проверку. Автоматический подбор остановлен.");return@evaluateJavascript}
            if(!samePage(web.url.orEmpty(),expected)){
                if(now>=end)halt("Не удалось открыть нужный раздел витрины.") else poll(g,end,600)
                return@evaluateJavascript
            }
            if(gate=="\"address\""){halt("На витрине не выбран адрес доставки.");return@evaluateJavascript}
            if(gate!="\"ready\""){
                if(now>=end)halt("Витрина не загрузилась.") else poll(g,end,600)
                return@evaluateJavascript
            }
            reading=true
            web.evaluateJavascript(quickStoreCardsScript){raw->
                if(!running||generation!=g||isFinishing||isDestroyed)return@evaluateJavascript
                reading=false
                if(!samePage(web.url.orEmpty(),expected)){poll(g,end,600);return@evaluateJavascript}
                val options=visibleOffers(raw,n.name,n.unit,n.amount).distinctBy{it.url}.take(3)
                val sampledAt=android.os.SystemClock.elapsedRealtime()
                if(options!=lastOffers){lastOffers=options;firstMatchAt=sampledAt}
                if(sampledAt>=end||(options.isNotEmpty()&&sampledAt-firstMatchAt>=1200L)){
                    quotes.add(Quote(n,options,if(options.isEmpty())"нет подходящей упаковки с ценой среди первых товаров" else ""))
                    index++;next()
                }else poll(g,end,650)
            }
        }
    }
    private fun review(){
        val selected=quotes.map{it.offers.firstOrNull()}.toMutableList()
        val limit=intent.getLongExtra("budget",0)
        val delivery=intent.getLongExtra("delivery",0)
        val other=intent.getLongExtra("other",0)
        val wrap=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(12))}
        val summary=TextView(this).apply{textSize=16f}
        wrap.addView(summary)
        fun updateTotal(){
            val count=selected.count{it!=null}
            val total=quotes.indices.sumOf{i->selected[i]?.offer?.total(quotes[i].need.amount)?:0L}+delivery+other
            status.text="Результат подбора: $count/${quotes.size}"
            val budgetStatus=when{
                total>limit->"Известные расходы выше бюджета."
                count<quotes.size->"Бюджет не подтверждён: часть цен неизвестна."
                else->"По показанным ценам укладывается. Сверь итог и наличие в магазине."
            }
            summary.text="Известные расходы с доставкой: "+rub(total)+"\nБюджет: "+rub(limit)+"\n"+budgetStatus+
                "\nСравниваем только первую выдачу. Товары в магазине не добавляются."
        }
        for((i,q) in quotes.withIndex()){
            wrap.addView(TextView(this).apply{text=q.need.name+" · "+q.need.amount+" "+q.need.unit;textSize=18f;setPadding(0,dp(14),0,dp(4))})
            if(q.offers.isEmpty()){
                wrap.addView(TextView(this).apply{text=q.missing})
                continue
            }
            val selectedViews=mutableListOf<RadioButton>()
            for((rank,option) in q.offers.withIndex()){
                val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL}
                if(option.image.isNotBlank()){
                    val image=ImageView(this).apply{scaleType=ImageView.ScaleType.CENTER_INSIDE;contentDescription="Фото товара"}
                    row.addView(image,LinearLayout.LayoutParams(dp(62),dp(62)))
                    loadCatalogThumbnail(image,option.image)
                }
                val offer=option.offer
                val info=RadioButton(this).apply{
                    text=offer.description+"\n"+offer.packages(q.need.amount)+" уп. = "+rub(offer.total(q.need.amount))+
                        if(rank==0)"\nДешевле остальных найденных вариантов" else "\nДругой вариант упаковки"
                    isChecked=rank==0
                }
                selectedViews.add(info)
                info.setOnClickListener{
                    selected[i]=option
                    selectedViews.forEach{it.isChecked=it===info}
                    updateTotal()
                }
                row.addView(info,LinearLayout.LayoutParams(0,-2,1f));wrap.addView(row)
            }
        }
        updateTotal()
        val d=AlertDialog.Builder(this).setTitle("Товары из Пятёрочки")
            .setView(ScrollView(this).apply{addView(wrap)})
            .setNegativeButton("Закрыть"){_,_->finish()}
        if(selected.any{it!=null})d.setPositiveButton("Сохранить товары"){_,_->
            val a=JSONArray()
            quotes.forEachIndexed{i,q->
                val f=selected[i]
                a.put(JSONObject().put("key",q.need.key).put("pack",f?.offer?.pack?:0L).put("price",f?.offer?.price?:-1L)
                    .put("url",f?.url.orEmpty()).put("title",f?.offer?.description.orEmpty()))
            }
            setResult(RESULT_OK,Intent().putExtra("quotes",a.toString()));finish()
        }
        d.show()
    }
    private val pageGate="""
        (function(){
          if(location.protocol!=='https:'||!['5ka.ru','www.5ka.ru'].includes(location.hostname))return 'pending';
          const body=(document.body?.innerText||'');
          if(document.getElementById('captcha_root')||/пройдите проверку, чтобы получить доступ|разверните картинку горизонтально/i.test(body.slice(0,4000)))return 'blocked';
          if(document.readyState==='loading'||!location.pathname.startsWith('/catalog/')||!body.trim())return 'pending';
          if(/(^|\n)\s*уточните адрес доставки\s*(\n|$)/i.test(body.slice(0,650)))return 'address';
          return 'ready';
        })()
    """.trimIndent()
    override fun onDestroy(){running=false;generation++;handler.removeCallbacksAndMessages(null);if(::web.isInitialized){web.stopLoading();web.destroy()};super.onDestroy()}
}
