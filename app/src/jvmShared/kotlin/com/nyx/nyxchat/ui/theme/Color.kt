/*
 * Copyright (C) 2022 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modifications Copyright (C) 2025-2026 Nyx Chat D.O.O., under the GNU AGPL version 3
 */

package com.nyx.nyxchat.ui.theme

import androidx.compose.ui.graphics.Color

/** What a glyph is painted in before its tint filter recolours it: only the shape and the alpha reach the screen. */
val GlyphInk = Color.Black

/** The opaque end of an alpha mask: under BlendMode.DstIn only its alpha counts. */
val MaskInk = Color.Black
