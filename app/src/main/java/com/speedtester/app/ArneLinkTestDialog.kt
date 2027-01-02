package com.speedtester.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.n2k02.networkcore.MeasurementLease
import dev.n2k02.networkcore.MeasurementMode
import dev.n2k02.networkcore.MeasurementRoute
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit manual route diagnostic, never started by app open/quick tile. */
@Composable
internal fun ArneLinkTestDialog(context:Context,server:URI,lifecycle:Lifecycle,
                                onDismiss:()->Unit,onLog:(String)->Unit){
    val scope=rememberCoroutineScope()
    var probe by remember{mutableStateOf<ArneLinkProbe?>(null)}
    val foreground=remember{AtomicBoolean(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var mode by remember{mutableStateOf(MeasurementMode.WIFI_ONLY)}
    var job by remember{mutableStateOf<Job?>(null)}
    var running by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf<ArneLinkProbe.Result?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    val stop={probe?.close();job?.cancel();Unit}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            foreground.set(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            if(event==Lifecycle.Event.ON_PAUSE||event==Lifecycle.Event.ON_STOP)stop()
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);foreground.set(false);stop()}
    }
    fun label(route:MeasurementRoute)=when(route){
        MeasurementRoute.WIFI->"Wi-Fi";MeasurementRoute.MOBILE->"Mobile data";else->"Default"
    }
    fun rate(value:Double)=String.format(Locale.US,"%.1f",value)
    AlertDialog(
        onDismissRequest={stop();onDismiss()},
        title={Text("ARNE link comparison")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Manual bounded transfer diagnostic. Rates include request setup and are not the standard saturation speed test.")
            listOf(MeasurementMode.WIFI_ONLY to "Wi-Fi only",MeasurementMode.MOBILE_ONLY to "Mobile data only",
                MeasurementMode.COMBINED to "Wi-Fi + mobile").forEach{(value,text)->
                Row(Modifier.fillMaxWidth().selectable(selected=mode==value,
                    enabled=!running,role=Role.RadioButton,onClick={mode=value;result=null;error=null}),
                    verticalAlignment=Alignment.CenterVertically){
                    RadioButton(selected=mode==value,onClick=null,enabled=!running)
                    Text(text)
                }
            }
            if(mode!=MeasurementMode.WIFI_ONLY){
                Text("Starting explicitly allows up to 10 MiB of mobile application payload for this test. Daily 30 MiB and monthly 300 MiB reserved payload limits apply. Actual billed/wire data may be higher.")
            }
            if(!MeasurementLease.available)Text("ARNE native measurement unavailable. The normal speed test is unchanged.")
            if(running)Text("Testing selected route(s)…")
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            result?.let{r->
                Text("Selected links download "+rate(r.down.aggregatePayloadMbps)+" Mbps · upload "+rate(r.up.aggregatePayloadMbps)+" Mbps")
                r.down.links.forEach{l->
                    val up=r.up.links.firstOrNull{it.route==l.route}
                    val ping=r.latencyNs[l.route]?.let{rate(it/1_000_000.0)+" ms"}?:"unavailable"
                    Text(label(l.route)+": ↓ "+rate(l.payloadMbps)+" · ↑ "+rate(up?.payloadMbps?:0.0)+" Mbps; TCP latency "+ping)
                }
                Text("Mobile reserved payload: "+rate(r.reservedMobilePayload/1048576.0)+" MiB")
            }
        }},
        confirmButton={
            Button(enabled=!running&&MeasurementLease.available,onClick=start@{
                val admission=SpeedUpdateAdmission.shared.begin("arne") ?: run {
                    error=SpeedUpdateAdmission.WAIT_MESSAGE
                    return@start
                }
                val selected=mode
                result=null;error=null;running=true
                val controller=ArneLinkProbe();probe=controller
                job=scope.launch {
                    try{result=controller.run(context,selected,server,selected!=MeasurementMode.WIFI_ONLY,{foreground.get()},onLog)}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){error="Test unavailable, stopped, or connection changed. No mixed-route result saved."}
                    finally{running=false}
                }.also { it.invokeOnCompletion { admission.close() } }
            }){Text(if(running)"Testing…" else if(mode==MeasurementMode.WIFI_ONLY)"Start Wi-Fi test" else "Allow mobile & start")}
        },
        dismissButton={TextButton(onClick={stop();onDismiss()}){Text(if(running)"Stop" else "Close")}}
    )
}
