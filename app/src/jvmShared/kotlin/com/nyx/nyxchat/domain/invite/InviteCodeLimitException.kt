package com.nyx.nyxchat.domain.invite

/**
 * A one-time code was not made because the account holds the most live codes the mediator allows and none of them can
 * be revoked: each is requested or taken, or its drop is still owed. It passes when the oldest has lived its 24 hours.
 */
class InviteCodeLimitException : IllegalStateException("too many live codes")
