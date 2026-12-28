package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.profiles.*
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.profile.ProfileScreen
import com.beykus.beygram.kmp.ui.profile.UiProfile
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

private enum class OwnProfileEditor { Name, Bio }

/** Only installed by the verified owner route in App; generic fixtures and guests
 * don't expose a decorative or unauthenticated edit destination. */
internal val LocalOpenOwnProfile = staticCompositionLocalOf<(() -> Unit)?> { null }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun OwnProfileDialog(
    gateway: TdGateway,
    identity: SelfProfileEditIdentity,
    onProfileRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    var session by remember(identity) { mutableStateOf<SelfProfileNameSession?>(null) }
    var profile by remember(identity) { mutableStateOf<SelfProfileNameSnapshot?>(null,referentialEqualityPolicy()) }
    var loading by remember(identity) { mutableStateOf(true) }
    var retry by remember(identity) { mutableIntStateOf(0) }
    var editor by remember(identity) { mutableStateOf<OwnProfileEditor?>(null) }
    var entryRevision by remember(identity) { mutableIntStateOf(0) }
    var first by remember(identity) { mutableStateOf("") }
    var last by remember(identity) { mutableStateOf("") }
    var bio by remember(identity) { mutableStateOf("") }
    var saving by remember(identity) { mutableStateOf(false) }
    var discard by remember(identity) { mutableStateOf(false) }
    var bioNeedsRefresh by remember(identity) { mutableStateOf(false) }
    var bioConflict by remember(identity) { mutableStateOf(false) }
    var banner by remember(identity) { mutableStateOf<String?>(null) }
    var active by remember(identity) { mutableStateOf(true) }
    DisposableEffect(identity) {
        active = true
        onDispose { active = false }
    }

    LaunchedEffect(gateway,identity,retry) {
        val loadRevision = entryRevision
        loading = true
        profile = null
        val opened = gateway.openSelfProfileName(identity)
        if (!active || entryRevision!=loadRevision || editor!=null) return@LaunchedEffect
        session = opened
        val refreshed = opened?.load()
        if (active && entryRevision==loadRevision && editor==null && session===opened) {
            if (opened != null && opened.isCurrent()) profile = refreshed
            loading = false
        }
    }
    val baseline = profile
    fun hasChanges(): Boolean = baseline != null && when (editor) {
        OwnProfileEditor.Name -> first.trim() != baseline.firstName || last.trim() != baseline.lastName
        OwnProfileEditor.Bio -> baseline.bio != null && bio != baseline.bio
        null -> false
    }
    fun finishEditor() {
        // If readback failed after a possible write, the old profile is not
        // an editable truth. Keep the dialog on its explicit reload screen.
        if (editor == OwnProfileEditor.Bio && bioNeedsRefresh) profile = null
        editor = null; discard = false; bioNeedsRefresh = false; bioConflict = false
    }
    fun applyBioReadback(previous: SelfProfileNameSnapshot, fresh: SelfProfileNameSnapshot?) {
        val actual = fresh?.bio
        if (fresh == null || actual == null) {
            bioNeedsRefresh = true; bioConflict = false
            return
        }
        // Preserve the draft. If someone changed the baseline, the user must
        // explicitly acknowledge the displayed new version before saving again.
        bioNeedsRefresh = false
        bioConflict = actual != previous.bio && actual != bio
        profile = fresh
        onProfileRefresh()
    }
    val screenRevision = entryRevision
    val screenEditor = editor
    val screenSession = session
    fun screenCurrent(): Boolean = active && entryRevision==screenRevision && editor==screenEditor &&
        profile===baseline && session===screenSession
    fun closeOrBack() {
        if (!screenCurrent() || saving) return
        if (editor != null) {
            if (hasChanges()) discard = true
            else finishEditor()
        } else onDismiss()
    }

    Dialog(onDismissRequest=::closeOrBack,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        val focus=LocalFocusManager.current
        val keyboard=LocalSoftwareKeyboardController.current
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
            contentAlignment=Alignment.Center) {
            val compact = maxWidth < 880.dp
            val surface = if (compact) Modifier.fillMaxSize().background(p.panel)
                else Modifier.padding(24.dp).widthIn(max=520.dp).fillMaxWidth().heightIn(max=720.dp)
                    .workspaceSurface(RoundedCornerShape(geometry.panelRadius),p.panel,
                        outline=geometry.classic,elevated=geometry.glass)
            Column(surface.testTag("ownProfileDialog")) {
                if (baseline == null || session?.isCurrent() != true) {
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(horizontal=8.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        DesktopIconButton(DesktopGlyph.Back,"Назад",::closeOrBack,size=48.dp,glyphSize=20.dp)
                        Text("Мой профиль",color=p.text,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                    }
                    Column(Modifier.fillMaxWidth().weight(1f).padding(20.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                        if (loading) CircularProgressIndicator()
                        else {
                            Text(banner ?: "Не удалось загрузить мой профиль.",color=p.text)
                            TextButton(onClick={if (screenCurrent() && !saving && !loading && editor==null) retry++},modifier=Modifier.testTag("ownProfileRetry")) { Text("Повторить") }
                        }
                    }
                } else if (editor == null) {
                    val entrySession = checkNotNull(session)
                    val entryRevisionAtComposition = entryRevision
                    fun canOpenEditor(): Boolean = active && !saving && !loading && editor == null &&
                        entryRevision == entryRevisionAtComposition && profile === baseline && session === entrySession && entrySession.isCurrent()
                    ProfileScreen(
                        profile=UiProfile(chatId=0L,title=baseline.title,username=baseline.username,
                            phone=baseline.phone,bio=baseline.bio.orEmpty()),
                        isOwnProfile=true,statusBanner=banner,onBack={ if (canOpenEditor()) onDismiss() },
                        onEditName={
                            if (canOpenEditor()) {
                                entryRevision++
                                first=baseline.firstName; last=baseline.lastName
                                discard=false; banner=null; editor=OwnProfileEditor.Name
                            }
                        },
                        onEditBio=if (baseline.bio != null) ({
                            if (canOpenEditor()) {
                                entryRevision++
                                bio=baseline.bio
                                bioNeedsRefresh=false; bioConflict=false
                                discard=false; banner=null; editor=OwnProfileEditor.Bio
                            }
                        }) else null,
                    )
                } else {
                    val opened = checkNotNull(session)
                    val field = checkNotNull(editor)
                    val isBio = field == OwnProfileEditor.Bio
                    // The same field and snapshot may be reopened after discard.
                    // Each entry has an exact revision; a retained Save, input,
                    // Back, refresh or conflict action belongs only to that entry.
                    val editorRevision = entryRevision
                    fun editorCurrent(): Boolean = active && entryRevision==editorRevision && editor==field &&
                        profile===baseline && session===opened && opened.isCurrent()
                    fun canSave(): Boolean = editorCurrent() && !saving && (if (isBio) {
                        !bioNeedsRefresh && !bioConflict && bio!=baseline.bio && validSelfProfileBio(bio,baseline.bioLimit)
                    } else {
                        (first.trim()!=baseline.firstName || last.trim()!=baseline.lastName) && validSelfProfileName(first,last)
                    })
                    fun saveEditor() {
                        if (!canSave()) return
                        focus.clearFocus(force=true)
                        keyboard?.hide()
                        val firstAtClick=first
                        val lastAtClick=last
                        val bioAtClick=bio
                        scope.launch(start=CoroutineStart.UNDISPATCHED) {
                            if (!canSave()) return@launch
                            saving=true; discard=false; banner=null
                            fun currentRoute(): Boolean = saving && editorCurrent() &&
                                (if (isBio) bio==bioAtClick else first==firstAtClick && last==lastAtClick)
                            try {
                                val outcome=if (isBio) opened.saveBio(baseline,bioAtClick,::currentRoute)
                                    else opened.saveName(baseline,firstAtClick,lastAtClick,::currentRoute)
                                if (!currentRoute()) return@launch
                                // A native timeout/rejection may be ambiguous. Never retry
                                // automatically or keep an editable unverified baseline.
                                val fresh=opened.load()
                                if (!currentRoute()) return@launch
                                if (isBio) {
                                    if (outcome == SelfProfileNameResult.Accepted && fresh?.bio == bioAtClick) {
                                        banner="Описание сохранено"
                                        profile=fresh
                                        finishEditor()
                                        onProfileRefresh()
                                    } else {
                                        // A failed/ambiguous request leaves the user's draft in
                                        // the editor. Only fresh readback can re-enable Save.
                                        banner=when(outcome) {
                                            SelfProfileNameResult.Accepted -> "Telegram подтвердил запрос, но описание не совпадает. Проверьте актуальную версию."
                                            SelfProfileNameResult.ChangedExternally -> "Описание изменилось в другом сеансе. Проверьте актуальную версию."
                                            SelfProfileNameResult.Unconfirmed -> "Не удалось подтвердить сохранение. Проверьте актуальное описание."
                                            SelfProfileNameResult.Invalid -> "Проверьте допустимую длину описания."
                                            SelfProfileNameResult.Unchanged -> null
                                            SelfProfileNameResult.Retired -> "Аккаунт изменился."
                                        }
                                        applyBioReadback(baseline,fresh)
                                    }
                                } else {
                                    banner=when(outcome) {
                                        SelfProfileNameResult.Accepted ->
                                            if (fresh!=null && fresh.firstName==firstAtClick.trim() && fresh.lastName==lastAtClick.trim()) "Имя сохранено"
                                            else "Telegram подтвердил запрос. Проверьте актуальное имя."
                                        SelfProfileNameResult.ChangedExternally -> "Имя изменилось в другом сеансе. Проверьте профиль и повторите изменение."
                                        SelfProfileNameResult.Unconfirmed -> "Не удалось подтвердить сохранение. Проверьте актуальное имя."
                                        SelfProfileNameResult.Invalid -> "Введите имя (не более 64 символов)."
                                        SelfProfileNameResult.Unchanged -> null
                                        SelfProfileNameResult.Retired -> "Аккаунт изменился."
                                    }
                                    profile=fresh
                                    finishEditor()
                                    if (fresh!=null) onProfileRefresh()
                                }
                            } finally { if (entryRevision==editorRevision) saving=false }
                        }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(horizontal=8.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        DesktopIconButton(DesktopGlyph.Back,"Назад",{ if(editorCurrent()) closeOrBack() },
                            modifier=Modifier.testTag("ownProfileEditBack"),enabled=!saving,size=48.dp,glyphSize=20.dp)
                        Text("Мой профиль",modifier=Modifier.weight(1f),fontSize=18.sp,
                            color=p.text,fontWeight=FontWeight.SemiBold)
                        TextButton(
                            enabled=canSave(),
                            modifier=Modifier.heightIn(min=48.dp).testTag(if (isBio) "ownProfileSaveBio" else "ownProfileSaveName")
                                .semantics { onClick(label="Сохранить") {
                                    if (canSave()) { saveEditor(); true } else false
                                } },
                            onClick=::saveEditor,
                        ) { Text(if(saving) "Сохранение…" else "Сохранить") }
                    }
                    if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (discard) Row(Modifier.padding(12.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("Есть несохранённые изменения.",color=p.text,modifier=Modifier.weight(1f))
                        TextButton(onClick={if(editorCurrent() && !saving && discard) { focus.clearFocus(force=true);keyboard?.hide();finishEditor() }},modifier=Modifier.testTag("ownProfileDiscard")) {
                            Text("Не сохранять")
                        }
                    }
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement=Arrangement.spacedBy(16.dp)) {
                        if (isBio) {
                            val count = selfProfileBioCount(bio)
                            OutlinedTextField(bio,{ if(editorCurrent() && !saving && !bioNeedsRefresh && !bioConflict && it.length<=16_384) bio=it },label={Text("О себе")},
                                supportingText={Text("$count / ${baseline.bioLimit}")},
                                isError=!validSelfProfileBio(bio,baseline.bioLimit),
                                minLines=3,maxLines=6,enabled=!saving && !bioNeedsRefresh && !bioConflict,shape=RoundedCornerShape(14.dp),
                                modifier=Modifier.fillMaxWidth().testTag("ownProfileBio"))
                            Text("Это описание увидят другие пользователи Telegram.",color=p.muted,fontSize=13.sp)
                            banner?.let { Text(it,color=MaterialTheme.colorScheme.error,
                                modifier=Modifier.testTag("ownProfileBioError")) }
                            if (bioNeedsRefresh) {
                                Text("Актуальное описание не загружено. Черновик сохранён.",color=p.text)
                                TextButton(enabled=!saving,modifier=Modifier.testTag("ownProfileBioRefresh"),onClick={
                                    scope.launch(start=CoroutineStart.UNDISPATCHED) {
                                        if (!editorCurrent() || saving || !bioNeedsRefresh) return@launch
                                        saving=true
                                        try {
                                            val fresh=opened.load()
                                            if (editorCurrent()) {
                                                applyBioReadback(baseline,fresh)
                                            }
                                        } finally { if (entryRevision==editorRevision) saving=false }
                                    }
                                }) { Text("Проверить описание") }
                            } else if (bioConflict) {
                                Text("Актуальное описание: "+baseline.bio.orEmpty().ifEmpty{"(пусто)"},color=p.text,
                                    modifier=Modifier.testTag("ownProfileBioConflict"))
                                TextButton(enabled=!saving,modifier=Modifier.testTag("ownProfileBioKeepDraft"),onClick={
                                    if (editorCurrent() && !saving && bioConflict) bioConflict=false
                                }) { Text("Продолжить с моим текстом") }
                                TextButton(enabled=!saving,modifier=Modifier.testTag("ownProfileBioUseCurrent"),onClick={
                                    if (editorCurrent() && !saving && bioConflict) {
                                        bio=baseline.bio.orEmpty(); bioConflict=false; banner=null
                                    }
                                }) { Text("Использовать актуальное") }
                            }
                        } else {
                            OutlinedTextField(first,{if(editorCurrent() && !saving && it.length<=64) first=it},label={Text("Имя")},
                                singleLine=true,enabled=!saving,shape=RoundedCornerShape(14.dp),
                                modifier=Modifier.fillMaxWidth().testTag("ownProfileFirstName"))
                            OutlinedTextField(last,{if(editorCurrent() && !saving && it.length<=64) last=it},label={Text("Фамилия")},
                                singleLine=true,enabled=!saving,shape=RoundedCornerShape(14.dp),
                                modifier=Modifier.fillMaxWidth().testTag("ownProfileLastName"))
                            Text("Это имя увидят другие пользователи Telegram.",color=p.muted,fontSize=13.sp)
                        }
                    }
                }
            }
        }
    }
}
