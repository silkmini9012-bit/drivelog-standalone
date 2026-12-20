package com.mini.drivelog.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mini.drivelog.MainActivity

/*
 * 어르신도 혼자 넘어갈 수 있게 하는 공용 화면 조각.
 * 원칙
 * - 사람이 직접 해야 하는 화면에는 노란 "직접 하실 차례" 표시를 붙인다
 *   (앱이 알아서 하는 화면과 한눈에 구분).
 * - 할 일은 번호 붙은 큰 카드로, 한 카드에 한 동작만.
 * - 눌러야 할 버튼은 실제 화면과 같은 색·글자로 작게 그려서 보여준다.
 */

val HandsOnYellow = Color(0xFFFFD43B)
private val GithubGreen = Color(0xFF2DA44E)
private val TeslaBlue = Color(0xFF3E6AE1)

/** 크롬 등 다른 화면에 가 있을 때, 일이 끝나면 앱을 앞으로 다시 데려온다. */
fun bringAppToFront(context: Context) {
    runCatching {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
    }
}

@Composable
fun HandsOnBadge(text: String = "👆 직접 하실 차례예요") {
    Box(
        modifier = Modifier
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(50))
            .background(HandsOnYellow)
            .padding(horizontal = 18.dp, vertical = 8.dp)
    ) {
        Text(text, color = Color.Black, fontSize = 19.sp, fontWeight = FontWeight.Bold)
    }
}

/** 920D-49E6 같은 코드를 크게, 반으로 나눠 보여준다. */
@Composable
fun BigCode(code: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        code.split('-').forEachIndexed { i, part ->
            if (i > 0) Text(" - ", fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text(
                part,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.sp,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

/** 번호 + 한 줄 설명 + (선택) 실제 화면처럼 그린 작은 그림 */
@Composable
fun StepCard(number: Int, text: String, picture: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape).background(HandsOnYellow),
            contentAlignment = Alignment.Center
        ) {
            Text("$number", color = Color.Black, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(text, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
            if (picture != null) {
                Spacer(Modifier.height(8.dp))
                picture()
            }
        }
    }
}

/** 실제 화면의 버튼처럼 생긴 작은 그림 */
@Composable
fun FakeButton(label: String, color: Color = GithubGreen) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(label, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun FakeTeslaButton(label: String) = FakeButton(label, TeslaBlue)

/** GitHub 코드 입력칸(8칸) 그림. 첫 칸을 손가락으로 가리킨다. */
@Composable
fun FakeCodeBoxes() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("👉", fontSize = 22.sp)
        Spacer(Modifier.width(4.dp))
        repeat(8) { i ->
            if (i == 4) Text(" - ", fontSize = 16.sp)
            Box(
                modifier = Modifier
                    .padding(1.dp)
                    .size(width = 18.dp, height = 24.dp)
                    .border(
                        2.dp,
                        if (i == 0) HandsOnYellow else MaterialTheme.colorScheme.outline,
                        RoundedCornerShape(4.dp)
                    )
            )
        }
    }
}

/** 길게 누르면 뜨는 "붙여넣기" 말풍선 그림 */
@Composable
fun FakePastePopup() {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF333333))
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text("붙여넣기", color = Color.White, fontSize = 17.sp)
    }
}

/** 준비물 한 줄: 아이콘 + 제목 + 설명 */
@Composable
fun PrepRow(icon: String, title: String, detail: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, fontSize = 30.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                detail,
                fontSize = 17.sp,
                lineHeight = 24.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
            )
        }
    }
}

/** 웹 화면 위에 띄우는 큰 "지금 할 일" 안내 (2줄까지, 노란 바탕) */
@Composable
fun BigInstruction(text: String, handsOn: Boolean) {
    Text(
        text,
        fontSize = 20.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        color = if (handsOn) Color.Black else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (handsOn) HandsOnYellow else MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    )
}
