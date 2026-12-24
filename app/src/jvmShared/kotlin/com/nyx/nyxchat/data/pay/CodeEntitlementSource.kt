package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.local.database.dao.PayDao
import com.nyx.nyxchat.data.local.database.entity.PayCodeEntity
import com.nyx.nyxchat.domain.pay.CodeStore
import com.nyx.nyxchat.domain.pay.Credential
import com.nyx.nyxchat.domain.pay.EntitlementSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The activation and family codes the person entered, each a credential of kind `code` to the issuer. The code of the
 * free month is one too, and comes last: the engine stops at the first credential that is signed, so the issuer
 * sees it only when no real code was.
 */
@Singleton
class CodeEntitlementSource @Inject constructor(private val dao: PayDao) :
    EntitlementSource,
    CodeStore {
    override suspend fun credentials(): List<Credential> = dao.codes().sortedBy { it.kind == PayCodeEntity.TRIAL }.map { Credential(CODE_KIND, it.code, renewable = it.kind != PayCodeEntity.TRIAL) }

    override suspend fun put(kind: String, code: String) = dao.putCode(PayCodeEntity(kind, code.trim()))

    override suspend fun drop(kind: String, code: String) = dao.dropCode(kind, code)

    override suspend fun has(kind: String): Boolean = dao.codes().any { it.kind == kind }

    private companion object {
        const val CODE_KIND = "code"
    }
}
