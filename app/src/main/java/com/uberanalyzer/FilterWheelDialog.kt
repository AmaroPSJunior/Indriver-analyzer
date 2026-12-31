package com.uberanalyzer

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import android.widget.FrameLayout
import android.widget.Toast
import kotlin.math.abs

/** Native, palette-aware reproduction of the approved centered three-row wheel. */
internal class FilterWheelDialog(
    private val activity: Activity,
    title: String,
    description: String,
    private val state: FilterWheelState,
    private val onSave: (Double, FilterWheelDialog) -> Boolean
) {
    private val palette = UiDesign.palette(activity)
    private val money = state.money
    private val dialog = Dialog(activity)
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
    private fun dialogWidth(): Int {
        val pane=activity.window.decorView.width.takeIf{it>0} ?: activity.resources.displayMetrics.widthPixels
        return minOf(dp(420),(pane-dp(20)).coerceAtLeast(dp(200)))
    }
    private val fractionLabel = "Décimos"
    private fun label(text: String, size: Float, color: Int = palette.text, bold: Boolean = false) =
        TextView(activity).apply {
            this.text=text; textSize=size; setTextColor(color)
            if (bold) typeface=Typeface.DEFAULT_BOLD
            gravity=Gravity.CENTER_VERTICAL
        }
    private fun descriptionText(text: String) = if (state.adjustedLegacyValue)
        "$text\nO valor anterior não cabe no novo seletor; a alteração só será aplicada ao salvar." else text
    private val detail=label(descriptionText(description),13f,palette.secondary)
    private val amount=label("",24f,palette.accent,true).apply { gravity=Gravity.CENTER }
    private lateinit var wholeWheel: Wheel
    private var partWheel: Wheel? = null
    private fun refresh() {
        amount.text=(if(money) "R$ " else "")+state.formatted()+(if(money) "/km" else " km")
        wholeWheel.refresh();partWheel?.refresh()
    }
    fun setDescription(text: String) { detail.text=descriptionText(text) }
    init {
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val panel=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            background=UiDesign.rounded(activity,palette.surface,18,palette.outline)
            setPadding(dp(20),dp(22),dp(20),dp(14))
        }
        panel.addView(label(title,20f,palette.text,true))
        panel.addView(detail,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(10)})
        panel.addView(amount,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(18);bottomMargin=dp(14)})
        val columns=LinearLayout(activity).apply {gravity=Gravity.CENTER;orientation=LinearLayout.HORIZONTAL}
        fun col(text: String,wheel: Wheel)=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER
            addView(label(text,12f,palette.secondary).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,dp(22)))
            addView(wheel,LinearLayout.LayoutParams(-1,dp(126)))
        }
        wholeWheel=Wheel(false,if(money) "Reais" else "Quilômetros")
        if(money) columns.addView(label("R$",14f,palette.secondary),LinearLayout.LayoutParams(-2,-1).apply{topMargin=dp(22);rightMargin=dp(4)})
        val pickers = LinearLayout(activity).apply {
            orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER
            addView(col(if(money) "Reais" else "Quilômetros",wholeWheel),LinearLayout.LayoutParams(0,-2,1f))
            if (money) {
                partWheel=Wheel(true,fractionLabel)
                addView(label(",",20f,palette.accent,true).apply {gravity=Gravity.CENTER},LinearLayout.LayoutParams(dp(16),dp(126)).apply{topMargin=dp(22)})
                addView(col(fractionLabel,checkNotNull(partWheel)),LinearLayout.LayoutParams(0,-2,1f))
            }
        }
        val selectedRow=View(activity).apply {
            background=UiDesign.rounded(activity,android.graphics.Color.TRANSPARENT,7,palette.accent,2)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable=false;isFocusable=false
        }
        columns.addView(FrameLayout(activity).apply {
            addView(pickers,FrameLayout.LayoutParams(-1,-2))
            addView(selectedRow,FrameLayout.LayoutParams(-1,dp(42)).apply {topMargin=dp(64)})
        },LinearLayout.LayoutParams(minOf(dp(if(money) 198 else 91),(dialogWidth()-dp(110)).coerceAtLeast(dp(96))),-2))
        columns.addView(label(if(money) "/km" else "km",14f,palette.secondary),LinearLayout.LayoutParams(-2,-1).apply{topMargin=dp(22);leftMargin=dp(4)})
        panel.addView(columns)
        panel.addView(label("Deslize os números para ajustar",12f,palette.secondary).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
        val actions=LinearLayout(activity).apply{gravity=Gravity.END;orientation=LinearLayout.HORIZONTAL}
        fun action(text:String,callback:()->Unit)=android.widget.Button(activity).apply{
            this.text=text; textSize=14f; setTextColor(palette.accent); isAllCaps=true
            background=ColorDrawable(android.graphics.Color.TRANSPARENT)
            minHeight=dp(48); minWidth=dp(76);setPadding(dp(8),0,dp(8),0)
            setOnClickListener{callback()}
        }
        actions.addView(action("Cancelar"){dialog.dismiss()})
        actions.addView(action("Salvar"){
            if(onSave(state.value(),this)) dialog.dismiss()
        })
        panel.addView(actions,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(16)})
        dialog.setContentView(ScrollView(activity).apply { isFillViewport=false;addView(panel) })
        dialog.setCanceledOnTouchOutside(true)
        refresh()
    }
    fun dismiss() { dialog.dismiss() }
    fun show() {
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            setLayout(dialogWidth(),ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(.60f)
        }
    }
    private inner class Wheel(private val fraction:Boolean, private val accessibleName:String): LinearLayout(activity) {
        private val rows=List(3){idx->
            label("",if(idx==1) 24f else 19f,if(idx==1) palette.text else palette.secondary,idx==1).apply{
                gravity=Gravity.CENTER; maxLines=1
                if (android.os.Build.VERSION.SDK_INT>=26) setAutoSizeTextTypeUniformWithConfiguration(10,if(idx==1)24 else 19,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                if(idx==1) background=UiDesign.rounded(activity,palette.input,7)
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        private var lastY=0f
        private var remainder=0f
        private var moved=false
        init {
            orientation=VERTICAL;gravity=Gravity.CENTER
            background=UiDesign.rounded(activity,palette.raisedSurface,10)
            rows.forEach{addView(it,LayoutParams(-1,0,1f))}
            isFocusable=true;isClickable=true
        }
        fun refresh(){rows.forEachIndexed{idx,row->row.text=state.label(fraction,idx-1)};contentDescription="$accessibleName: ${state.label(fraction,0)}"}
        private fun move(delta:Int){state.step(fraction,delta);this@FilterWheelDialog.refresh()}
        override fun onInterceptTouchEvent(event: MotionEvent)=true
        override fun onTouchEvent(event:MotionEvent):Boolean {
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{parent.requestDisallowInterceptTouchEvent(true);lastY=event.y;remainder=0f;moved=false;return true}
                MotionEvent.ACTION_MOVE->{val delta=lastY-event.y;lastY=event.y;remainder+=delta
                    if(abs(remainder)>=dp(28)){val steps=(remainder/dp(28)).toInt();move(steps);remainder-=steps*dp(28);moved=true};return true}
                MotionEvent.ACTION_UP->{if(!moved){if(event.y<height/3f)move(-1)else if(event.y>height*2/3f)move(1);performClick()};parent.requestDisallowInterceptTouchEvent(false);return true}
                MotionEvent.ACTION_CANCEL->{parent.requestDisallowInterceptTouchEvent(false);return true}
            }
            return true
        }
        override fun performClick():Boolean{super.performClick();return true}
        override fun onKeyDown(keyCode:Int,event:android.view.KeyEvent):Boolean=when(keyCode){
            android.view.KeyEvent.KEYCODE_DPAD_UP->{move(-1);true}
            android.view.KeyEvent.KEYCODE_DPAD_DOWN->{move(1);true}
            else->super.onKeyDown(keyCode,event)
        }
        override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo){
            super.onInitializeAccessibilityNodeInfo(info);info.className="android.widget.NumberPicker";info.isScrollable=true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
        override fun performAccessibilityAction(action:Int,args:android.os.Bundle?):Boolean=when(action){
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD->{move(1);announceForAccessibility(contentDescription);true}
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD->{move(-1);announceForAccessibility(contentDescription);true}
            else->super.performAccessibilityAction(action,args)
        }
    }
}
