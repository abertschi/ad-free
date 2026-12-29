/*
 * Ad Free
 * Copyright (c) 2017 by abertschi, www.abertschi.ch
 * See the file "LICENSE" for the full license governing this code.
 */

package ch.abertschi.adfree

import ch.abertschi.adfree.ad.AdEvent
import ch.abertschi.adfree.ad.AdObservable
import ch.abertschi.adfree.ad.AdObserver
import ch.abertschi.adfree.ad.EventType
import ch.abertschi.adfree.model.PreferencesFactory
import ch.abertschi.adfree.plugin.PluginHandler
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.jetbrains.anko.AnkoLogger
import org.jetbrains.anko.info
import java.util.concurrent.TimeUnit


/**
 * Created by abertschi on 14.08.17.
 */
class AdStateController(private val audioController: AudioController,
                        private val adPluginHandler: PluginHandler,
                        private val notificationChannel: NotificationChannel,
                        private val castManager: GoogleCastManager,
                        private val prefs: PreferencesFactory) :
        AdObserver, AnkoLogger {

    private var activeState: EventType? = EventType.NO_AD
    private val timeoutInMs: Long = 120_000
    private val minNoAdDebounceMs: Long = 600
    private var timeoutDisposable: Disposable? = null
    private var unmuteDisposable: Disposable? = null

    override fun onAdEvent(event: AdEvent, observable: AdObservable) {
        if (activeState != EventType.IS_AD && event.eventType == EventType.IS_AD) {
            activeState = EventType.IS_AD
            onAd(observable)
        }
        if (activeState != EventType.NO_AD && event.eventType == EventType.NO_AD) {
            onNoAd(observable)
        }
        if (activeState != EventType.IGNORE_AD && event.eventType == EventType.IGNORE_AD) {
            onIgnoreAd(observable)
        }
        if (event.eventType == EventType.SHOWCASE) {
            onShowCase(observable)
        }
    }

    fun onShowCase(observable: AdObservable) {
        resetUnmuteDelay()
        activeState = EventType.SHOWCASE
        adPluginHandler.forceStopPlugin {
            audioController.muteMusicStream()
            castManager.muteAudio()
            notificationChannel.showDefaultAdNotification {
                observable.requestIgnoreAd()
            }
            adPluginHandler.trialRunPlugin()
            resetTimeout()
            startTimeout {
                observable.requestNoAd()
            }
        }
    }

    fun onIgnoreAd(observable: AdObservable) {
        info { "AdEvent Change: IGNORE_AD" }
        resetUnmuteDelay()
        resetTimeout()
        activeState = EventType.IGNORE_AD

        adPluginHandler.forceStopPlugin {
            audioController.unmuteMusicStream()
            castManager.unmuteAudio()
            notificationChannel.hideDefaultAdNotification()
        }
    }

    fun onNoAd(observable: AdObservable) {
        info { "AdEvent Change: NO_ADD" }
        resetUnmuteDelay()
        resetTimeout()
        activeState = EventType.NO_AD

        val doUnmute = {
            if (activeState == EventType.NO_AD) {
                castManager.unmuteAudio()
                adPluginHandler.stopPlugin {
                    if (activeState == EventType.NO_AD) {
                        notificationChannel.hideDefaultAdNotification()
                        audioController.unmuteMusicStream()
                    }
                }
            }
        }

        val delayMs = maxOf(prefs.getDelaySeconds() * 1000L, minNoAdDebounceMs)
        unmuteDisposable = Observable.timer(delayMs, TimeUnit.MILLISECONDS)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({
                    info("delaying unmute by ${delayMs}ms")
                    doUnmute()
                }, { err ->
                    info("delayed unmute failed: $err")
                })
    }

    fun onAd(observable: AdObservable) {
        info { "AdEvent Change: IS_ADD" }
        val wasUnmutePending = unmuteDisposable?.isDisposed == false
        resetUnmuteDelay()
        resetTimeout()
        startTimeout {
            observable.requestNoAd()
        }
        if (wasUnmutePending) {
            return
        }
        castManager.muteAudio()
        audioController.muteMusicStream()
        adPluginHandler.runPlugin()
        notificationChannel.showDefaultAdNotification {
            observable.requestIgnoreAd()
        }
    }

    private fun startTimeout(callable: () -> Unit) {
        timeoutDisposable = Observable.just(true)
                .delay(timeoutInMs, TimeUnit.MILLISECONDS)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread()).map {
                    callable()
                }.subscribe()
    }

    private fun resetTimeout() {
        if (timeoutDisposable?.isDisposed == false) {
            timeoutDisposable!!.dispose()
        }
    }

    private fun resetUnmuteDelay() {
        if (unmuteDisposable?.isDisposed == false) {
            unmuteDisposable!!.dispose()
        }
        unmuteDisposable = null
    }
}