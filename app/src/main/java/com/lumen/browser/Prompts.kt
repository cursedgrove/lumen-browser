package com.lumen.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

/** Completes a GeckoResult at most once (dialogs can be both clicked and cancelled). */
class Reply<T> {
    val result = GeckoResult<T>()
    private var done = false
    fun send(value: T) {
        if (!done) { done = true; result.complete(value) }
    }
}

/**
 * Handles web page dialogs: alert/confirm/prompt, <select> dropdowns, file uploads
 * (so you can attach files on claude.ai) and pop-up windows.
 */
class Prompts(private val activity: Activity) : PromptDelegate {

    private var pendingFile: Pair<PromptDelegate.FilePrompt, Reply<PromptResponse>>? = null

    override fun onAlertPrompt(
        session: GeckoSession, prompt: PromptDelegate.AlertPrompt
    ): GeckoResult<PromptResponse> {
        val r = Reply<PromptResponse>()
        AlertDialog.Builder(activity)
            .setTitle(prompt.title)
            .setMessage(prompt.message)
            .setPositiveButton(android.R.string.ok) { _, _ -> r.send(prompt.dismiss()) }
            .setOnCancelListener { r.send(prompt.dismiss()) }
            .show()
        return r.result
    }

    override fun onButtonPrompt(
        session: GeckoSession, prompt: PromptDelegate.ButtonPrompt
    ): GeckoResult<PromptResponse> {
        val r = Reply<PromptResponse>()
        AlertDialog.Builder(activity)
            .setTitle(prompt.title)
            .setMessage(prompt.message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                r.send(prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE))
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                r.send(prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE))
            }
            .setOnCancelListener { r.send(prompt.dismiss()) }
            .show()
        return r.result
    }

    override fun onTextPrompt(
        session: GeckoSession, prompt: PromptDelegate.TextPrompt
    ): GeckoResult<PromptResponse> {
        val r = Reply<PromptResponse>()
        val input = EditText(activity).apply {
            setText(prompt.defaultValue ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(activity)
            .setTitle(prompt.title)
            .setMessage(prompt.message)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> r.send(prompt.confirm(input.text.toString())) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> r.send(prompt.dismiss()) }
            .setOnCancelListener { r.send(prompt.dismiss()) }
            .show()
        return r.result
    }

    override fun onChoicePrompt(
        session: GeckoSession, prompt: PromptDelegate.ChoicePrompt
    ): GeckoResult<PromptResponse> {
        val r = Reply<PromptResponse>()
        // Flatten <optgroup>s into a single list.
        val flat = mutableListOf<PromptDelegate.ChoicePrompt.Choice>()
        fun walk(items: Array<PromptDelegate.ChoicePrompt.Choice>?) {
            items?.forEach { c ->
                if (c.items != null) walk(c.items)
                else if (!c.separator && !c.disabled) flat.add(c)
            }
        }
        walk(prompt.choices)
        val labels = flat.map { it.label ?: "" }.toTypedArray()
        val builder = AlertDialog.Builder(activity).setTitle(prompt.message)

        if (prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE) {
            val checked = flat.map { it.selected }.toBooleanArray()
            builder.setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val ids = flat.filterIndexed { i, _ -> checked[i] }.map { it.id }.toTypedArray()
                    r.send(prompt.confirm(ids))
                }
                .setNegativeButton(android.R.string.cancel) { _, _ -> r.send(prompt.dismiss()) }
        } else {
            val current = flat.indexOfFirst { it.selected }
            builder.setSingleChoiceItems(labels, current) { d, which ->
                r.send(prompt.confirm(flat[which].id))
                d.dismiss()
            }
        }
        builder.setOnCancelListener { r.send(prompt.dismiss()) }.show()
        return r.result
    }

    override fun onFilePrompt(
        session: GeckoSession, prompt: PromptDelegate.FilePrompt
    ): GeckoResult<PromptResponse> {
        val r = Reply<PromptResponse>()
        val mimes = prompt.mimeTypes?.filter { it.contains('/') }?.toTypedArray() ?: emptyArray()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mimes.size == 1) mimes[0] else "*/*"
            if (mimes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimes)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE)
        }
        pendingFile = prompt to r
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQ_FILE)
        } catch (e: Exception) {
            pendingFile = null
            r.send(prompt.dismiss())
        }
        return r.result
    }

    /** Call from Activity.onActivityResult. */
    fun onFileResult(data: Intent?) {
        val (prompt, r) = pendingFile ?: return
        pendingFile = null
        val uris = mutableListOf<Uri>()
        data?.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
        if (uris.isEmpty()) data?.data?.let { uris.add(it) }
        when {
            uris.isEmpty() -> r.send(prompt.dismiss())
            uris.size == 1 -> r.send(prompt.confirm(activity, uris[0]))
            else -> r.send(prompt.confirm(activity, uris.toTypedArray()))
        }
    }

    override fun onPopupPrompt(
        session: GeckoSession, prompt: PromptDelegate.PopupPrompt
    ): GeckoResult<PromptResponse> = GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))

    companion object {
        const val REQ_FILE = 4101
    }
}
