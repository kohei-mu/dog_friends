package com.example.dogfriendlog.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.example.dogfriendlog.DogViewModel
import com.example.dogfriendlog.data.Photo

internal fun sortedPhotos(rows: List<Photo>) = rows.sortedWith(compareBy<Photo> { it.sortOrder }.thenBy { it.id })

@Composable
internal fun Thumbnail(photo: Photo?, vm: DogViewModel, modifier: Modifier = Modifier) {
    if (photo == null) Surface(modifier, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) { Text("犬") }
    }
    else AsyncImage(vm.repository.files.file(photo), "犬友の写真", modifier.clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
}

@Composable
internal fun Gallery(photos: List<Photo>, dogId: String, editable: Boolean, vm: DogViewModel) {
    var selected by rememberSaveable { mutableStateOf("") }
    var remove by rememberSaveable { mutableStateOf(false) }
    var selectedInputs by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) selectedInputs = ArrayList(uris.map { it.toString() })
    }
    if (selectedInputs.isNotEmpty()) AlertDialog(
        onDismissRequest = { selectedInputs = arrayListOf() },
        title = { Text("写真を追加（${selectedInputs.size}枚）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(selectedInputs) { uri ->
                        AsyncImage(android.net.Uri.parse(uri), "選択した写真", Modifier.size(80.dp), contentScale = ContentScale.Crop)
                    }
                }
                Text("端末内にコピーします。写真の位置情報などのメタデータは除去します。")
            }
        },
        dismissButton = { TextButton(onClick = { selectedInputs = arrayListOf() }) { Text("キャンセル") } },
        confirmButton = {
            TextButton(enabled = editable, onClick = {
                val uris = selectedInputs.map(android.net.Uri::parse)
                selectedInputs = arrayListOf()
                vm.perform("写真を保存できませんでした。選択した写真の形式や空き容量をご確認ください。") {
                    vm.repository.addPhotos(dogId, uris)
                }
            }) { Text("保存") }
        })

    if (photos.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(photos, key = { it.id }) { photo ->
            Thumbnail(photo, vm, Modifier.size(96.dp).clickable { selected = photo.id })
        }
    }
    TextButton(enabled = editable, onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("写真を追加") }
    if (editable) Text("共有時は飼い主の顔・自宅・車両番号などの写り込みにご注意ください。", style = MaterialTheme.typography.bodySmall)
    val photo = photos.find { it.id == selected }
    if (photo != null) {
        if (remove) Confirm("写真を削除", "端末内の写真を削除します。", "削除する", { remove = false }) {
            remove = false
            vm.perform { vm.repository.deletePhoto(photo.id); selected = "" }
        }
        else AlertDialog(onDismissRequest = { selected = "" }, title = { Text(if (photo == photos.first()) "代表写真" else "写真") },
            text = {
                Column {
                    AsyncImage(vm.repository.files.file(photo), "犬友の写真", Modifier.fillMaxWidth().height(260.dp))
                    if (editable) {
                        TextButton(onClick = { vm.perform { vm.repository.representative(photo.id) } }) { Text("代表写真にする") }
                        TextButton(onClick = { remove = true }) { Text("写真を削除") }
                    }
                }
            }, confirmButton = { TextButton(onClick = { selected = "" }) { Text("閉じる") } })
    }
}
