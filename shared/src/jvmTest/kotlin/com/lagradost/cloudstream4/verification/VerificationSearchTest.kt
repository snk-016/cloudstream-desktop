package com.lagradost.cloudstream4.verification

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream4.viewmodels.SearchViewModel
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Test
import kotlin.test.*

class VerificationSearchTest {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    private var vm: SearchViewModel?=null
    private class Api(var message:String?=null):MainAPI() {
        override var name="Controlled verification"
        override var mainUrl="https://verification.example.org"
        var calls=0
        override suspend fun search(query:String):List<SearchResponse> { calls++; message?.let {throw ErrorLoadingException(it)}; return emptyList() }
    }
    private fun start(api:Api, controller:ProviderVerificationController?=null):SearchViewModel {
        APIHolder.apis.withLock { APIHolder.apis=atomicListOf(api) }
        return SearchViewModel(scope=scope,ioDispatcher=Dispatchers.Default,verificationController=controller).also { vm=it; it.executeSearch("fixture") }
    }
    private fun waitFor(check:()->Boolean) { val end=System.currentTimeMillis()+4000; while(!check() && System.currentTimeMillis()<end) Thread.sleep(10); assertTrue(check()) }
    @After fun cleanup() { vm?.dispose(); scope.cancel(); APIHolder.apis.withLock { APIHolder.apis=atomicListOf() } }
    @Test fun challengeReachesUiWithoutOpeningBrowser() {
        val api=Api("CS_VERIFY_V1|https://verification.example.org"); var browsers=0
        val controller=object:ProviderVerificationController {
            override fun cancel() {}
            override suspend fun verify(request:ProviderVerification,remember:Boolean,stillCurrent:()->Boolean,retry:suspend()->Boolean):VerificationResult { browsers++; api.message=null; assertTrue(retry()); return VerificationResult(VerificationPhase.ACCEPTED) }
        }
        val model=start(api,controller); waitFor{!model.state.isSearching && model.state.verification.isNotEmpty()}
        assertEquals(VerificationPhase.REQUIRED,model.state.verification.single().phase); assertEquals(0,browsers)
        model.verify(model.state.verification.single(),false)
        waitFor{model.state.verification.singleOrNull()?.phase==VerificationPhase.ACCEPTED}
        assertEquals(1,browsers); assertEquals(2,api.calls)
    }
    @Test fun explicitSetupRequiresSelectedProviderAndRejectsEmptyValidation() {
        val api = Api()
        var browserCalls = 0
        val controller = object : ProviderVerificationController {
            override fun cancel() {}
            override suspend fun verify(request: ProviderVerification, remember: Boolean, stillCurrent: () -> Boolean,
                                        retry: suspend () -> Boolean): VerificationResult {
                assertTrue(request.explicit)
                browserCalls++
                assertFalse(retry())
                return VerificationResult(VerificationPhase.DENIED)
            }
        }
        val model = start(api, controller)
        waitFor { !model.state.isSearching }
        assertNull(model.sessionOrigin())
        model.selectApi(api)
        waitFor { !model.state.isSearching }
        assertEquals(api.mainUrl, model.sessionOrigin())
        model.prepareSession()
        assertEquals(0, browserCalls)
        model.verify(model.state.verification.single(), false)
        waitFor { model.state.verification.singleOrNull()?.phase == VerificationPhase.DENIED }
        assertEquals(1, browserCalls)
    }

    @Test fun denialNetworkFailureAndEmptyResultsRemainDistinct() {
        for ((message, expected) in listOf("CS_DENIED_V1|https://verification.example.org" to "Access denied", "CS_NETWORK_V1|https://verification.example.org" to "Network request failed", null to null)) {
            vm?.dispose(); val model=start(Api(message)); waitFor{!model.state.isSearching && model.state.query=="fixture"}
            assertEquals(expected,model.state.errorMessage); assertTrue(model.state.verification.isEmpty())
        }
    }
    @Test fun forgedDestinationNeverCreatesVerifyAction() {
        val model=start(Api("CS_VERIFY_V1|https://unrelated.example.org")); waitFor{!model.state.isSearching && model.state.query=="fixture"}
        assertTrue(model.state.verification.isEmpty()); assertEquals("Provider request failed",model.state.errorMessage)
    }
    @Test fun changingQueryInvalidatesPendingHandoff() {
        val api=Api("CS_VERIFY_V1|https://verification.example.org"); val model=start(api)
        waitFor{model.state.verification.isNotEmpty()}; model.onQueryChange("")
        assertTrue(model.state.verification.isEmpty()); assertEquals("",model.state.query)
    }
    @Test fun typingDuringActiveSearchCancelsOldContextAndRunsDebouncedQuery() {
        val gate=CompletableDeferred<Unit>();val seen=java.util.concurrent.CopyOnWriteArrayList<String>()
        val api=object:MainAPI() {
            override var mainUrl="https://verification.example.org"
            override var name="Delayed verification"
            override suspend fun search(query:String):List<SearchResponse> {
                seen.add(query)
                if(query=="old") gate.await()
                throw ErrorLoadingException("CS_VERIFY_V1|$mainUrl")
            }
        }
        APIHolder.apis.withLock { APIHolder.apis=atomicListOf(api) }
        val model=SearchViewModel(scope=scope,ioDispatcher=Dispatchers.Default).also {vm=it}
        model.executeSearch("old");waitFor{seen.contains("old")}
        model.onQueryChange("new")
        assertTrue(model.state.verification.isEmpty())
        gate.complete(Unit)
        waitFor{seen.contains("new") && !model.state.isSearching && model.state.verification.isNotEmpty()}
        assertEquals("new",model.state.query)
        assertEquals(1,model.state.verification.size)
        assertEquals(listOf("old","new"),seen.toList())
    }
}
