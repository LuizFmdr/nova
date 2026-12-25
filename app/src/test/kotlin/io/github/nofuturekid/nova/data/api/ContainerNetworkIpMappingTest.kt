package io.github.nofuturekid.nova.data.api

import io.github.nofuturekid.nova.graphql.GetDockerContainersQuery
import io.github.nofuturekid.nova.graphql.type.ContainerPortType
import io.github.nofuturekid.nova.graphql.type.ContainerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Why: "Open Web UI" puts [io.github.nofuturekid.nova.data.model.Container.networkIp] in place of
 * the host in the template's URL. A container with a published port is reached through the host's
 * address; putting its internal Docker IP there instead gives a page that never loads.
 */
class ContainerNetworkIpMappingTest {
    private fun map(networks: Map<String, String>, publicPort: Int?): String? {
        val c = GetDockerContainersQuery.Container(
            id = "c1", names = listOf("/app"), image = "app:latest", state = ContainerState.RUNNING,
            status = "Up", autoStart = true, iconUrl = null, isUpdateAvailable = null, isRebuildReady = null,
            webUiUrl = "http://host.example:8080/",
            ports = listOf(GetDockerContainersQuery.Port(privatePort = 80, publicPort = publicPort, type = ContainerPortType.TCP)),
            mounts = null,
            networkSettings = mapOf("Networks" to networks.mapValues { mapOf("IPAddress" to it.value) }),
            labels = null,
        )
        return GetDockerContainersQuery.Data(GetDockerContainersQuery.Docker(listOf(c))).toContainers().single().networkIp
    }

    @Test fun a_user_defined_bridge_with_a_published_port_keeps_the_host_address() {
        assertNull(map(mapOf("proxynet" to "172.18.0.18"), publicPort = 8080))
    }

    @Test fun a_macvlan_container_without_a_published_port_uses_its_own_lan_ip() {
        assertEquals("192.0.2.40", map(mapOf("br0" to "192.0.2.40"), publicPort = null))
    }

    @Test fun the_default_bridge_keeps_the_host_address() {
        assertNull(map(mapOf("bridge" to "172.17.0.3"), publicPort = 8080))
        assertNull(map(mapOf("bridge" to "172.17.0.3"), publicPort = null))
    }
}
