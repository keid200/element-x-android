/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.impl.scanner

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.enterprise.api.EnterpriseService
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.matrix.api.scanner.ContentScannerUrlProvider

@ContributesBinding(AppScope::class)
class DefaultContentScannerUrlProvider(
    private val enterpriseService: EnterpriseService,
) : ContentScannerUrlProvider {
    override suspend fun getContentScannerUrl(homeserver: String): Result<String?> {
        return runCatchingExceptions {
            // TODO get the actual content scanner url from the well-known endpoint in the enterprise module
            "http://192.168.1.38:8080"
        }
    }
}
