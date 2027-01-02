package com.uberanalyzer.diagnostics

import android.app.Activity
import android.net.Uri
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/** Export only by explicit choice of destination in the Android document picker. */
internal object DiagnosticPanel {
    fun show(activity:Activity, onChanged:()->Unit, onExport:(Long)->Unit) {
        val state=AnalyzerDiagnostics.session.status()
        val stoppedIdentity=AnalyzerDiagnostics.session.stoppedIdentity()
        val root=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            val pad=(16*resources.displayMetrics.density).toInt()
            setPadding(pad,pad,pad,pad)
        }
        val status=TextView(activity).apply {
            text=when {
                state.recording->"Gravando • ${state.events} registros • até ${(state.remainingMs+999)/1000} s restantes"
                state.remainingMs>0->"Parado • ${state.events} registros • exporte em até ${(state.remainingMs+999)/1000} s"
                else->"Desligado. Nenhum registro guardado."
            }
        }
        root.addView(TextView(activity).apply {
            text="Ative apenas com o carro parado. Registra categorias, hierarquia e estados técnicos das corridas por até 10 minutos. Não grava nomes, endereços, valores, imagens ou coordenadas. Tudo fica na memória; nada é enviado automaticamente."
        })
        root.addView(status)
        val dialog=AlertDialog.Builder(activity).setTitle("Diagnóstico seguro").setView(root)
            .setNegativeButton("Fechar",null).create()
        fun action(label:String,enabled:Boolean,run:()->Unit) {
            root.addView(Button(activity).apply{
                text=label;isEnabled=enabled;setOnClickListener{dialog.dismiss();run();onChanged()}
            })
        }
        action("Iniciar sessão (10 min)",state.remainingMs==0L){
            val code=try {
                val info=activity.packageManager.getPackageInfo(activity.packageName,0)
                if(android.os.Build.VERSION.SDK_INT>=28)info.longVersionCode.toInt() else info.versionCode
            }catch(_:Exception){0}
            AnalyzerDiagnostics.start(code)
        }
        action("Parar gravação",state.recording){AnalyzerDiagnostics.stop()}
        action("Exportar JSON",!state.recording && state.events>0){
            AlertDialog.Builder(activity).setTitle("Exportar diagnóstico")
                .setMessage("Você escolherá onde salvar o relatório técnico. Depois de salvo, o arquivo fica sob seu controle, mesmo após apagar a sessão. Só compartilhe com quem você escolher.")
                .setNegativeButton("Cancelar",null).setPositiveButton("Escolher destino"){_,_->
                    stoppedIdentity?.let(onExport)
                        ?: Toast.makeText(activity,"A sessão não está mais disponível.",Toast.LENGTH_LONG).show()
                }.show()
        }
        action("Apagar sessão",state.remainingMs>0){AnalyzerDiagnostics.clear()}
        dialog.show()
    }
    fun export(activity:Activity, uri:Uri,permit:DiagnosticSession.ExportPermit) {
        Thread({
            val ok=runCatching {
                val data=AnalyzerDiagnostics.session.exportAuthorized(permit) ?: return@runCatching false
                activity.contentResolver.openOutputStream(uri,"w")?.use{it.write(data.toByteArray(Charsets.UTF_8))}!=null
            }.getOrDefault(false)
            activity.runOnUiThread {
                if(!activity.isFinishing&&!activity.isDestroyed) Toast.makeText(activity,
                    if(ok)"Diagnóstico exportado." else "Não foi possível exportar. A sessão pode ter expirado.",Toast.LENGTH_LONG).show()
            }
        },"diagnostic-export").start()
    }
}
