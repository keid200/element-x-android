/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.home.impl.spaces

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Inject
import io.element.android.features.invite.api.SeenInvitesStore
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.RoomMember
import io.element.android.libraries.matrix.api.room.RoomMembersState
import io.element.android.libraries.matrix.api.room.StartDMResult
import io.element.android.libraries.matrix.api.room.joinedRoomMembers
import io.element.android.libraries.matrix.api.room.startDM
import io.element.android.libraries.matrix.ui.safety.rememberHideInvitesAvatar
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map

@Inject
class HomeSpacesPresenter(
    private val client: MatrixClient,
    private val seenInvitesStore: SeenInvitesStore,
) : Presenter<HomeSpacesState> {
    @Composable
    override fun present(): HomeSpacesState {
        val coroutineScope = rememberCoroutineScope()
        val hideInvitesAvatar by client.rememberHideInvitesAvatar()
        val spaceRooms by remember {
            client.spaceService.topLevelSpacesFlow.map { it.toImmutableList() }
        }.collectAsState(persistentListOf())
        var selectedSpaceRoomId by remember { mutableStateOf<RoomId?>(null) }
        val selectedRoomId = selectedSpaceRoomId ?: spaceRooms.firstOrNull()?.roomId
        var selectedSpaceMembers by remember { mutableStateOf<ImmutableList<RoomMember>?>(null) }
        var pendingOpenRoomId by remember { mutableStateOf<RoomId?>(null) }

        val seenSpaceInvites by remember {
            seenInvitesStore.seenRoomIds().map { it.toImmutableSet() }
        }.collectAsState(persistentSetOf())

        LaunchedEffect(selectedRoomId) {
            selectedSpaceMembers = null
            val roomId = selectedRoomId ?: return@LaunchedEffect
            val room = client.getRoom(roomId) ?: return@LaunchedEffect
            room.updateMembers()
            room.membersStateFlow.collect { membersState ->
                selectedSpaceMembers = when (membersState) {
                    RoomMembersState.Unknown -> null
                    else -> membersState.joinedRoomMembers().toImmutableList()
                }
            }
        }

        fun handleEvent(event: HomeSpacesEvents) {
            when (event) {
                is HomeSpacesEvents.SelectSpace -> selectedSpaceRoomId = event.roomId
                is HomeSpacesEvents.StartChatWithMember -> coroutineScope.launch {
                    when (val result = client.startDM(event.userId, createIfDmDoesNotExist = true)) {
                        is StartDMResult.Success -> pendingOpenRoomId = result.roomId
                        StartDMResult.DmDoesNotExist -> Unit
                        is StartDMResult.Failure -> Unit
                    }
                }
                HomeSpacesEvents.ClearPendingOpenRoom -> pendingOpenRoomId = null
            }
        }

        return HomeSpacesState(
            space = CurrentSpace.Root,
            spaceRooms = spaceRooms,
            selectedSpaceRoomId = selectedRoomId,
            selectedSpaceMembers = selectedSpaceMembers,
            pendingOpenRoomId = pendingOpenRoomId,
            seenSpaceInvites = seenSpaceInvites,
            hideInvitesAvatar = hideInvitesAvatar,
            // TODO enable once we can link to the screen to explore public spaces
            canExploreSpaces = false,
            eventSink = ::handleEvent,
        )
    }
}
