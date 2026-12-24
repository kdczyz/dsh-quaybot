package com.dsh.remote.codex

import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class CodexPermissionMappingTest {

    @Test
    fun `permission presets map to exact Codex approvalPolicy and sandbox values`() {
        assertEquals("on-request", codexApprovalPolicyFor("read-only"))
        assertEquals("read-only", codexSandboxModeFor("read-only"))
        assertEquals("readOnly", codexSandboxPolicyFor("read-only")["type"]?.jsonPrimitive?.content)

        assertEquals("on-request", codexApprovalPolicyFor("workspace-write"))
        assertEquals("workspace-write", codexSandboxModeFor("workspace-write"))
        assertEquals("workspaceWrite", codexSandboxPolicyFor("workspace-write")["type"]?.jsonPrimitive?.content)

        assertEquals("never", codexApprovalPolicyFor("danger-full-access"))
        assertEquals("danger-full-access", codexSandboxModeFor("danger-full-access"))
        assertEquals("dangerFullAccess", codexSandboxPolicyFor("danger-full-access")["type"]?.jsonPrimitive?.content)
    }

    @Test
    fun `unknown preset safely falls back to workspace-write`() {
        assertEquals("on-request", codexApprovalPolicyFor("unknown"))
        assertEquals("workspace-write", codexSandboxModeFor("unknown"))
        assertEquals("workspaceWrite", codexSandboxPolicyFor("unknown")["type"]?.jsonPrimitive?.content)
    }
}
