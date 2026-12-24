package com.nyx.nyxchat.di

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.pay.AnchoredDirectoryKeys
import com.nyx.nyxchat.data.pay.CodeEntitlementSource
import com.nyx.nyxchat.data.pay.EngineIssueNow
import com.nyx.nyxchat.data.pay.FamilySlotsTransport
import com.nyx.nyxchat.data.pay.MediatorFundTransport
import com.nyx.nyxchat.data.pay.MediatorPayKeysSource
import com.nyx.nyxchat.data.pay.MediatorSessionEnforce
import com.nyx.nyxchat.data.pay.NaviaPayCrypto
import com.nyx.nyxchat.data.pay.OwnPayDevices
import com.nyx.nyxchat.data.pay.PayFacts
import com.nyx.nyxchat.data.pay.PayIssuerOrigin
import com.nyx.nyxchat.data.pay.PayIssuerTransport
import com.nyx.nyxchat.data.pay.PayStatePrefs
import com.nyx.nyxchat.data.pay.PayUiPrefs
import com.nyx.nyxchat.data.pay.RoomActiveChats
import com.nyx.nyxchat.data.pay.RoomPayWallet
import com.nyx.nyxchat.data.pay.RoomSlotCodes
import com.nyx.nyxchat.data.pay.play.PlayEntitlementSource
import com.nyx.nyxchat.domain.pay.ActiveChats
import com.nyx.nyxchat.domain.pay.CodeSource
import com.nyx.nyxchat.domain.pay.CodeStore
import com.nyx.nyxchat.domain.pay.DeferredPayFunding
import com.nyx.nyxchat.domain.pay.EntitlementSource
import com.nyx.nyxchat.domain.pay.FundTransport
import com.nyx.nyxchat.domain.pay.IssueCode
import com.nyx.nyxchat.domain.pay.IssueNow
import com.nyx.nyxchat.domain.pay.IssueTransport
import com.nyx.nyxchat.domain.pay.PayCrypto
import com.nyx.nyxchat.domain.pay.PayDevices
import com.nyx.nyxchat.domain.pay.PayDirectoryKeys
import com.nyx.nyxchat.domain.pay.PayEngine
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.pay.PayKeysSource
import com.nyx.nyxchat.domain.pay.PaySession
import com.nyx.nyxchat.domain.pay.PayStateStore
import com.nyx.nyxchat.domain.pay.PayUiState
import com.nyx.nyxchat.domain.pay.PayWallet
import com.nyx.nyxchat.domain.pay.SessionEnforce
import com.nyx.nyxchat.domain.pay.SlotCodeStore
import com.nyx.nyxchat.domain.pay.SlotsTransport
import com.nyx.nyxchat.domain.pay.SubscriptionFacts
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/** Bindings of the subscription tokens (`docs/protocols/pay.md`). The Play source joins the credentials with `@IntoSet`. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PayModule {
    @Binds abstract fun wallet(wallet: RoomPayWallet): PayWallet

    @Binds abstract fun activeChats(chats: RoomActiveChats): ActiveChats

    @Binds abstract fun crypto(crypto: NaviaPayCrypto): PayCrypto

    @Binds abstract fun directoryKeys(keys: AnchoredDirectoryKeys): PayDirectoryKeys

    @Binds abstract fun keysSource(source: MediatorPayKeysSource): PayKeysSource

    @Binds abstract fun devices(devices: OwnPayDevices): PayDevices

    @Binds abstract fun state(state: PayStatePrefs): PayStateStore

    @Binds abstract fun issuer(transport: PayIssuerTransport): IssueTransport

    @Binds abstract fun funds(transport: MediatorFundTransport): FundTransport

    @Binds abstract fun funding(funding: DeferredPayFunding): PayFunding

    @Binds abstract fun session(engine: PayEngine): PaySession

    @Binds @IntoSet
    abstract fun codes(source: CodeEntitlementSource): EntitlementSource

    @Binds @IntoSet
    abstract fun play(source: PlayEntitlementSource): EntitlementSource

    @Binds abstract fun codeStore(source: CodeEntitlementSource): CodeStore

    @Binds abstract fun slotCodes(store: RoomSlotCodes): SlotCodeStore

    @Binds abstract fun slotsTransport(transport: FamilySlotsTransport): SlotsTransport

    @Binds abstract fun uiState(prefs: PayUiPrefs): PayUiState

    @Binds abstract fun sessionEnforce(source: MediatorSessionEnforce): SessionEnforce

    @Binds abstract fun facts(facts: PayFacts): SubscriptionFacts

    @Binds abstract fun gate(gate: com.nyx.nyxchat.domain.pay.SubscriptionGate): com.nyx.nyxchat.domain.pay.PaywallGate

    @Binds abstract fun issueNow(issue: EngineIssueNow): IssueNow

    @Binds abstract fun issueCode(issue: EngineIssueNow): IssueCode

    companion object {
        @Provides
        fun codeSource(): CodeSource = CodeSource.Random

        @Provides
        @Singleton
        fun issuerOrigin(): PayIssuerOrigin = PayIssuerOrigin(BuildConfig.PAY_ISSUER_URL.trim().trimEnd('/').takeIf { it.isNotEmpty() })
    }
}
