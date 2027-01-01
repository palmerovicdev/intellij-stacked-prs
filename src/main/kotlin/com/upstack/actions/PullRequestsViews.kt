package com.upstack.actions

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import java.awt.Component

/**
 * Refresca la lista y el detalle nativos de Pull Requests despues de escribir en un PR.
 * Se invocan sus propias acciones de recarga por id, con el componente de donde salio el
 * menu como contexto; si alguna no existe o no aplica a ese contexto, no hace nada.
 */
internal object PullRequestsViews {

    private val RELOAD_ACTIONS = listOf("Github.PullRequest.Details.Reload", "Github.PullRequest.List.Reload")

    fun reload(component: Component) {
        if (!component.isShowing) return
        val manager = ActionManager.getInstance()
        for (id in RELOAD_ACTIONS) {
            val action = manager.getAction(id) ?: continue
            manager.tryToExecute(action, null, component, ActionPlaces.UNKNOWN, true)
        }
    }
}
