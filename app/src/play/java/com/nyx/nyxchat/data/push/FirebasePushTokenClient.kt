package com.nyx.nyxchat.data.push

import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

/**
 * [PushTokenClient] over [FirebaseMessaging] and [FirebaseInstallations].
 *
 * Constructing it touches nothing; its calls are the app's only use of the Firebase API.
 * `FirebaseInitProvider` starts Firebase in every process whatever this class does, but the manifest
 * keeps FCM auto-init off, so the Firebase SDK itself fetches no token and creates no Firebase
 * Installation until one of these calls runs. Nothing here turns auto-init on: the push registrar
 * fetches the token itself, on each registration.
 */
class FirebasePushTokenClient
@Inject
constructor() : PushTokenClient {
    override suspend fun deleteToken() {
        FirebaseMessaging.getInstance().deleteToken().await()
    }

    override suspend fun fetchToken(): String = FirebaseMessaging.getInstance().token.await()

    override suspend fun deleteInstallation() {
        FirebaseInstallations.getInstance().delete().await()
    }
}
