package com.smith.nrswitch

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A Phosphor icon in the surrounding text colour. */
@Composable
fun Ph(id: Int, description: String? = null, size: Dp = 20.dp) =
    Icon(painterResource(id), description, Modifier.size(size))
