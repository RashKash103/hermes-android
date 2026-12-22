package io.github.rashkash103.hermes.ui.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.Picture
import io.github.rashkash103.hermes.data.PictureRepository
import io.github.rashkash103.hermes.data.PictureShape
import io.github.rashkash103.hermes.data.PictureShelf

/** What the Library's pictures do. */
class PictureActions(
  val onMake: (String, PictureShape) -> Unit = { _, _ -> },
  val onSave: (Picture) -> Unit = {},
  val onShare: (Picture) -> Unit = {},
  val onDelete: (Picture) -> Unit = {},
)

/** The Library's Pictures: those Hermes made from the phone, newest first, and "Make a picture". */
@Composable
internal fun PicturesSection(shelf: PictureShelf, images: Map<String, ImageBitmap>, onMake: () -> Unit, onOpen: (Picture) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("library-pictures")) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        "Pictures",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
      )
      if (shelf.canMake) {
        FilledTonalButton(onClick = onMake, modifier = Modifier.testTag("library-make-picture")) {
          Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
          Text("Make a picture", Modifier.padding(start = 8.dp))
        }
      }
    }
    if (shelf.pictures.isEmpty()) {
      Text(
        "Describe a picture and Hermes draws it with the image tool you set up in Hermes. It's kept here.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
      )
    } else {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(shelf.pictures, key = { it.id }) { p ->
          Surface(
            onClick = { onOpen(p) },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.height(140.dp).aspectRatio(p.shape.ratio).testTag("library-picture-${p.id}").semantics { contentDescription = p.prompt },
          ) { PictureImage(images[p.id], null) }
        }
      }
    }
  }
}

@Composable
private fun PictureImage(image: ImageBitmap?, description: String?, modifier: Modifier = Modifier) {
  if (image != null) {
    Image(image, description, contentScale = ContentScale.Crop, modifier = modifier.fillMaxSize())
  } else {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      Icon(painterResource(R.drawable.ic_image), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** A sheet to describe a picture and pick its shape; while Hermes draws, it says so. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MakePictureSheet(making: Boolean, onMake: (String, PictureShape) -> Unit, onDismiss: () -> Unit) {
  ModalBottomSheet(onDismissRequest = { if (!making) onDismiss() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    MakePictureForm(making, onMake)
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MakePictureForm(making: Boolean, onMake: (String, PictureShape) -> Unit, startPrompt: String = "") {
  var prompt by rememberSaveable { mutableStateOf(startPrompt) }
  var shape by rememberSaveable { mutableStateOf(PictureShape.Square) }
  Column(
    verticalArrangement = Arrangement.spacedBy(16.dp),
    modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp).testTag("picture-sheet"),
  ) {
    Text("Make a picture", style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(
      value = prompt,
      onValueChange = { prompt = it.take(PictureRepository.MAX_PROMPT) },
      label = { Text("Describe it") },
      enabled = !making,
      minLines = 3,
      modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).testTag("picture-prompt"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      PictureShape.entries.forEach { s ->
        FilterChip(selected = shape == s, onClick = { shape = s }, enabled = !making, label = { Text(s.label) }, modifier = Modifier.testTag("picture-shape-${s.wire}"))
      }
    }
    AnimatedContent(making, label = "making") { busy ->
      if (busy) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          LoadingIndicator(Modifier.size(40.dp))
          Text("Hermes is drawing it. This can take a minute.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      } else {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
          Button(onClick = { onMake(prompt, shape) }, enabled = prompt.isNotBlank(), modifier = Modifier.testTag("picture-make")) { Text("Make it") }
        }
      }
    }
  }
}

/** One picture, full screen: what it was made from, and save, share or delete. */
@Composable
internal fun PictureViewer(
  picture: Picture,
  image: ImageBitmap?,
  actions: PictureActions,
  onDismiss: () -> Unit,
  snackbar: androidx.compose.material3.SnackbarHostState? = null,
) {
  var deleting by rememberSaveable { mutableStateOf(false) }
  if (deleting) {
    AlertDialog(
      onDismissRequest = { deleting = false },
      icon = { Icon(painterResource(R.drawable.ic_delete), null) },
      title = { Text("Delete this picture?") },
      text = { Text("It's removed from Hermes and from every phone. A copy saved to Photos stays.") },
      confirmButton = {
        TextButton(onClick = { deleting = false; actions.onDelete(picture); onDismiss() }, modifier = Modifier.testTag("picture-delete-confirm")) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
    )
  }
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize().testTag("picture-viewer")) {
      Box(Modifier.fillMaxSize()) {
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.ic_close), "Close") }
          Text("Picture", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 8.dp))
          IconButton(onClick = { deleting = true }, modifier = Modifier.testTag("picture-delete")) { Icon(painterResource(R.drawable.ic_delete), "Delete") }
        }
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().aspectRatio(picture.shape.ratio)) {
          PictureImage(image, picture.prompt)
        }
        SelectionContainer { Text(picture.prompt, style = MaterialTheme.typography.bodyLarge) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { actions.onSave(picture) }, enabled = image != null, modifier = Modifier.testTag("picture-save")) {
            Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp))
            Text("Save to Photos", Modifier.padding(start = 8.dp))
          }
          OutlinedButton(onClick = { actions.onShare(picture) }, enabled = image != null, modifier = Modifier.testTag("picture-share")) {
            Icon(painterResource(R.drawable.ic_share), null, Modifier.size(18.dp))
            Text("Share", Modifier.padding(start = 8.dp))
          }
        }
      }
      snackbar?.let {
        androidx.compose.material3.SnackbarHost(it, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
      }
      }
    }
  }
}
