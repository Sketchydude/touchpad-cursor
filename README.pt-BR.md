[English](README.md) | **Português (BR)** | [Español](README.es.md)

# Touchpad Cursor

[![CI — Unit Tests & APK Build](https://github.com/Sketchydude/touchpad-cursor/actions/workflows/ci.yml/badge.svg)](https://github.com/Sketchydude/touchpad-cursor/actions/workflows/ci.yml)
[![Última Release](https://img.shields.io/github/v/release/Sketchydude/touchpad-cursor)](https://github.com/Sketchydude/touchpad-cursor/releases/latest)
[![Licença: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Aplicativo Android nativo (**100% Java 11 puro**, **zero dependências externas**, **sem Gradle**, **sem JNI**, **sem root**) que transforma a área interna da tela do próprio celular em um touchpad estilo notebook para controlar um cursor flutuante — com **arraste simultâneo ao vivo em tempo real** e **rolagem pixel-a-pixel contínua com 2 dedos** a até ~120 Hz (limite de injeção de `8 ms`).

As margens da tela permanecem sempre livres para que os gestos de navegação do sistema continuem funcionando normalmente.

- **Idiomas embutidos no app:** Português, English, Español
- **Compatibilidade:** Android 8.0+ (API 26–34+, validado no Android 14 / HyperOS)
- **Privacidade em primeiro lugar:** zero telemetria, zero anúncios, zero acesso à internet externa, 100% código aberto auditável

---

## Capturas de Tela

| Modo Escuro (Motor V5 ativo) | Modo Claro (DayNight) | Aparência e Gestos |
| :---: | :---: | :---: |
| <img src="docs/screenshots/ui-dark-home.png" alt="Modo Escuro com Motor Evdev V5 autenticado" width="240" /> | <img src="docs/screenshots/ui-light-home.png" alt="Modo Claro da tela de Ajustes" width="240" /> | <img src="docs/screenshots/ui-dark-gestures.png" alt="Aparência e referência visual de gestos" width="240" /> |

---

## Mapa de Gestos

| Gesto | Ação | Detalhes |
|---|---|---|
| **1 dedo, movimento** | Move o cursor | Sensibilidade configurável (`0.3×–5.0×`, padrão `1.6×`) |
| **1 dedo, toque curto** | Clique esquerdo | Solta `< 320 ms`, deslocamento `< 14 dp` |
| **2 toques seguidos** | Clique duplo | Segundo toque dentro de `320 ms`, travado na posição do cursor |
| **Tocar 2× e segurar na 2ª** *(padrão)* | **Arraste simultâneo ao vivo** | Segura `160 ms` na 2ª batida; cursor muda para cruz de 4 pontas sobre halo translúcido; atraso do clique configurável (`0–350 ms`, padrão `180 ms`) evita clique antes de arrastar |
| **Segurar 1 dedo parado** *(opcional)* | **Arraste simultâneo ao vivo** | `300 ms` parado (`≤ 12 dp`), com clique instantâneo (`0 ms`) |
| **2 dedos (vertical ou horizontal)** | **Rolagem simultânea em tempo real** | Rolagem contínua a até ~120 Hz (limite de injeção de `8 ms`), regulador (`0.2×–3.0×`) e opção de inverter |
| **2 dedos parados** *(ou pressão longa)* | Clique direito / menu de contexto | `< 320 ms` sem movimento (configurável em Ajustes) |
| **3 dedos** | Desativa o modo touchpad | Duração `< 450 ms`, deslocamento `< 20 dp` |

### Outros recursos

- **Pausa automática com o teclado:** detecta janelas `TYPE_INPUT_METHOD` via `getWindows()` (sem ler texto de tela), oculta o cursor e devolve 100% da tela ao teclado enquanto aberto.
- **Ativação automática em paisagem (90° e 270°):** ativa o touchpad ao girar para paisagem e desativa ao voltar para retrato. Se o ponteiro já estiver ligado manualmente em retrato, ele **permanece ligado** ao retornar de paisagem.
- **Notificação persistente e atalho nos Quick Settings:** ações rápidas para **Pausar/Retomar**, **Ajustes** e **Sair**, além de um botão nativo (`Touchpad`) na central de controle do Android para ligar/desligar com 1 toque.
- **Interface moderna Claro/Escuro e ícone Material You:** tema DayNight automático e ícone adaptativo monocromático mantendo zero bibliotecas externas.
- **Aparência em tempo real:** contorno da área do touchpad (`1 dp` azul translúcido) e anel de confirmação de clique alternáveis sem reiniciar o serviço.

---

## Download e Instalação

O Touchpad Cursor funciona em **dois modos**:
1. **Modo Padrão (Sem PC / Sem ADB):** cliques, clique duplo, clique direito, desativar com 3 dedos e rolagem de fallback funcionam logo após instalar o APK e ativar a Acessibilidade.
2. **Motor Evdev Real-Time V5 (Opcional, 1 comando ADB, sem root):** libera **arraste simultâneo ao vivo** e **rolagem pixel-a-pixel contínua com 2 dedos** (até ~120 Hz / limite de injeção de `8 ms`), continuando ativo após desconectar o cabo USB até o aparelho reiniciar.

### Opção A — Android Padrão (Pixel, Samsung, Motorola, AOSP)

1. Baixe o APK mais recente (`touchpad-cursor-vX.Y.Z-bN.apk`) em [**GitHub Releases**](https://github.com/Sketchydude/touchpad-cursor/releases/latest) *(opcionalmente confira a integridade com `SHA256SUMS.txt`)*.
2. Instale o APK direto no celular — **ou** via ADB pelo computador ([Baixar Android Platform Tools](https://developer.android.com/tools/releases/platform-tools)):
   ```bash
   adb install -r -g touchpad-cursor-vX.Y.Z-bN.apk
   ```
3. No **Android 13+**, se a chave de Acessibilidade ficar bloqueada por *Configurações restritas*:
   - Vá em **Configurações → Apps → Touchpad Cursor → ⋮ (canto superior direito) → Permitir configurações restritas** *(ou execute `adb shell appops set com.touchpadcursor ACCESS_RESTRICTED_SETTINGS allow`)*.
4. Ative **Touchpad Cursor** em **Configurações → Acessibilidade**.
5. *(Opcional, para arraste simultâneo e rolagem contínua)* Inicie o **Motor Evdev Real-Time V5** abaixo.

### Opção B — Xiaomi / HyperOS

No **Xiaomi / HyperOS**, o bloqueio de instalação externa e injeção exige esta ordem exata antes de instalar pelo ADB:

1. **Ative as Opções de desenvolvedor** (*Configurações → Sobre o telefone → tocar repetidamente em Versão do OS*).
2. Em **Configurações → Configurações adicionais → Opções de desenvolvedor**, ative:
   - **Depuração USB**
   - **Instalar via USB** *(evita `INSTALL_FAILED_USER_RESTRICTED`)*
   - **Depuração USB (Configurações de segurança)** *(obrigatório no HyperOS para liberar injeção de eventos pelo daemon — mesma opção exigida pelo `scrcpy`)*
3. **Desative a otimização do sistema (antes de instalar via ADB):**
   - Ainda dentro de **Opções de desenvolvedor**, role até o final.
   - Toque repetidamente (**spamme**) o botão **Redefinir para valores padrão** (*Reset to default values*) várias vezes seguidas até aparecer a chave oculta **Ativar otimização do sistema** *(Otimização MIUI)*.
   - **Desative** essa opção.
4. **Instale (ou atualize) o APK via ADB:**
   ```bash
   adb install -r -g touchpad-cursor-vX.Y.Z-bN.apk
   ```
   *(Ao atualizar o app, o HyperOS pode desativar a chave de acessibilidade — basta reativá-la no passo 5.)*
5. Abra **Configurações → Acessibilidade → Apps transferidos** e ative **Touchpad Cursor**.
6. Inicie o **Motor Evdev Real-Time V5** abaixo.

> [!WARNING]
> **Efeito colateral da Otimização do sistema no HyperOS:** Ao desativar **Ativar otimização do sistema**, os planos de fundo retornam ao padrão do sistema. Após concluir a instalação do APK, basta religar a **Otimização do sistema** e reaplicar o plano de fundo escolhido — o pacote de ícones que você estava usando volta automaticamente ao aplicar o plano de fundo.

---

## Iniciando o Motor Evdev Real-Time V5 (Opcional, ADB, sem root)

Execute após instalar (e sempre que reiniciar o celular ou atualizar o APK). Assim que o cartão nos **Ajustes** ficar verde (**"Motor ativo: Evdev Real-Time V5 (autenticado)"**), o cabo USB pode ser desconectado — o daemon continua rodando em segundo plano até o aparelho reiniciar.

### Linux / macOS

Use o script incluído [`start-bridge.sh`](start-bridge.sh):

```bash
./start-bridge.sh
```

Ou execute diretamente o comando único (também disponível no botão **Copiar comando ADB** dentro do app):

```bash
adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true' && \
adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &' && \
sleep 1 && adb shell 'cat /data/local/tmp/touchpad-bridge.log'
```

### Windows (PowerShell)

```powershell
adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true'
adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &'
Start-Sleep -Seconds 1
adb shell 'cat /data/local/tmp/touchpad-bridge.log'
```

### Windows (Prompt de Comando / CMD)

```cmd
adb shell "pkill -f '[M]ouseBridgeDaemon' 2>/dev/null || true"
adb shell "APK=$(pm path com.touchpadcursor | head -n1 | tr -d '\r' | cut -d: -f2); setsid app_process -Djava.class.path=\"$APK\" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &"
timeout /t 1 /nobreak >nul
adb shell "cat /data/local/tmp/touchpad-bridge.log"
```

---

## Transparência de Privacidade e Segurança

Como serviços de Acessibilidade têm alto privilégio no Android, cada permissão do Touchpad Cursor é reduzida ao mínimo absoluto (veja o modelo de ameaças completo em [`SECURITY.md`](SECURITY.md)):

- **`INTERNET`**: usada **exclusivamente** em loopback `127.0.0.1:41973` para falar com o `MouseBridgeDaemon` local. O app nunca acessa nenhum servidor externo, define `android:usesCleartextTraffic="false"` e não possui nenhum SDK de análise/telemetria.
- **`POST_NOTIFICATIONS`**: usada apenas para a notificação persistente de controle (Pausar / Ajustes / Sair).
- **Não pede `SYSTEM_ALERT_WINDOW` nem `WRITE_SETTINGS`**.
- **`canRetrieveWindowContent="true"` e `flagRetrieveInteractiveWindows`**: exigidos pelo Android API 26+ apenas para que `getWindows()` detecte quando o teclado (`TYPE_INPUT_METHOD`) abre e pause o touchpad automaticamente, além de permitir a rolagem de fallback sem ADB no `LiveScrollHelper` (veja a justificativa técnica completa e o `grep` de auditoria em [`SECURITY.md`](SECURITY.md#accessibility-permission-rationale)). **Nenhum texto de tela, senha ou dado pessoal é lido, registrado ou armazenado.** Quem preferir não usar detecção de janelas do teclado pode desativar **Pausar com o teclado** nos Ajustes (ou optar por não ativar o serviço de acessibilidade).
- **Backup bloqueado**: `android:allowBackup="false"`, `android:fullBackupContent="false"` e `data_extraction_rules.xml` impedem a exportação de preferências e tokens de sessão por backup em nuvem ou transferência entre aparelhos.

---

## Arquitetura (Protocolo V5 — *Kernel Evdev Real-Time + HMAC-SHA256 Mútuo*)

1. **Buraco Físico Real com 4 Painéis (`SplitTouchpadOverlay`):**
   - 4 janelas `TYPE_ACCESSIBILITY_OVERLAY` públicas (`TOP`, `BOTTOM`, `LEFT`, `RIGHT`) cercam um micro-buraco físico de `8×8 dp` exatamente sob a ponta do cursor, permitindo que toques injetados atravessem direto para o app subjacente sem loops de autoativação e sem depender de APIs ocultas.
2. **Motor Evdev Real-Time V5 (`MouseBridgeDaemon` + `EvdevTouchTracker`):**
   - Daemon Java puro embutido no próprio APK, executado como usuário `shell` (UID `2000`, sem root) via `setsid app_process`.
   - Descobre a tela sensível ao toque via `getevent -p` e lê pacotes binários `struct input_event` diretamente de `/dev/input/eventX` (abaixo do `InputDispatcher` e do `InputVerifier` do Android 14).
   - Injeta fluxos limpos de ponteiro único (`deviceId = -1`, `SOURCE_TOUCHSCREEN`) a até ~120 Hz (`MIN_MOVE_INJECT_INTERVAL_MS = 8 ms`) em todas as 4 rotações (`0°`, `90°`, `180°`, `270°`) com re-ancoragem infinita nas bordas.
3. **Autenticação Mútua HMAC-SHA256 (`BridgeAuthUtil` + `BridgeAuthReceiver`):**
   - Ao iniciar, o daemon gera um token aleatório de **256 bits** (`SecureRandom`, nunca impresso em logs) e o entrega exclusivamente ao `com.touchpadcursor/.BridgeAuthReceiver` via broadcast explícito protegido por `android.permission.DUMP` (restrito ao `shell`/sistema, inacessível a apps de terceiros).
   - Toda conexão TCP em `127.0.0.1:41973` executa desafio-resposta mútuo `HMAC-SHA256` (`CHAL <serverNonce>` → `AUTH2 <clientNonce> <clientMac>` → `OK AUTH2 <serverMac>`) verificado em tempo constante (`MessageDigest.isEqual`). O token cru nunca trafega pelo socket, servidores falsos na porta `41973` são rejeitados e toda leitura de linha tem limite rígido de `256 bytes` contra ataques DoS de memória.

---

## Compilando do Código-Fonte (sem Gradle)

### Requisitos

- **JDK 11+** (`javac`, `keytool`)
- **Android SDK** com `build-tools` (`aapt2`, `d8`, `zipalign`, `apksigner`) e `platforms/android-34/android.jar`
- `zip` e `bash`

### Build e Versionamento

A versão é centralizada em [`version.properties`](version.properties):

```bash
# Compilações locais de desenvolvimento exigem autorização explícita da senha dev:
./build.sh --allow-dev-keystore                # Compila a versão atual de version.properties
./build.sh --allow-dev-keystore --bump-patch   # Incrementa PATCH e VERSION_CODE e compila
./build.sh --allow-dev-keystore --bump-minor   # Incrementa MINOR, zera PATCH, incrementa VERSION_CODE
./build.sh --allow-dev-keystore --bump-major   # Incrementa MAJOR, zera MINOR/PATCH, incrementa VERSION_CODE
```

Os APKs assinados são gerados em `dist/` (`dist/touchpad-cursor-vX.Y.Z-bN.apk` + atalho `dist/touchpad-cursor-latest.apk`), e o `build.sh` imprime a impressão digital SHA-256 do certificado de assinatura. Executar `./build.sh` sem `KEY_PASS` (ou com a senha dev padrão) falha caso `--allow-dev-keystore` não seja passado explicitamente.

> **Assinatura para Releases Públicas:** nunca versione sua chave privada (`keystore/` está no `.gitignore`). Assine releases públicas com um keystore dedicado salvo fora do repositório:
> ```bash
> KEYSTORE_FILE=/caminho/seguro/release.jks KEY_ALIAS=minha_chave KEY_PASS='senha_forte' ./build.sh
> sha256sum dist/touchpad-cursor-v*.apk > dist/SHA256SUMS.txt
> ```
> Guarde backup seguro do keystore de release — ele é obrigatório para todas as atualizações futuras.

### Executando os Testes Automatizados (35 unitários + 12 do daemon + 7 do cliente em loopback, Java puro)

Veja [`docs/testing.md`](docs/testing.md), [`docs/manual-test-checklist.md`](docs/manual-test-checklist.md) e [`CONTRIBUTING.md`](CONTRIBUTING.md) para a estratégia completa de testes (incluindo o workflow de smoke test em emulador Android 14) e guia de contribuição.

```bash
ANDROID_JAR="${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-34/android.jar"
mkdir -p build/test-classes
javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JAR" -d build/test-classes \
  src/com/touchpadcursor/GeometryState.java \
  src/com/touchpadcursor/TouchpadPrefs.java \
  src/com/touchpadcursor/InjectionMode.java \
  src/com/touchpadcursor/Diag.java \
  src/com/touchpadcursor/TouchpadSessionState.java \
  src/com/touchpadcursor/MultiFingerGestureTracker.java \
  src/com/touchpadcursor/GestureEngine.java \
  src/com/touchpadcursor/EvdevTouchTracker.java \
  src/com/touchpadcursor/LandscapeAutoController.java \
  src/com/touchpadcursor/BridgeAuthUtil.java \
  src/com/touchpadcursor/BridgeProtocol.java \
  src/com/touchpadcursor/EvdevSessionController.java \
  src/com/touchpadcursor/AndroidInputBackend.java \
  src/com/touchpadcursor/MouseBridgeDaemon.java \
  src/com/touchpadcursor/MouseBridgeClient.java \
  src/com/touchpadcursor/SettingsUiModel.java \
  test/com/touchpadcursor/TouchpadUnitTests.java \
  test/com/touchpadcursor/MouseBridgeDaemonTests.java \
  test/com/touchpadcursor/MouseBridgeClientTests.java
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.TouchpadUnitTests
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.MouseBridgeDaemonTests
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.MouseBridgeClientTests
```

---

## Licença

Distribuído sob a licença **MIT**. Veja [`LICENSE`](LICENSE) para mais detalhes.
