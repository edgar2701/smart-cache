# Publicar 0.1.0: pasos manuales

Esta lista la ejecuta Edgar, en este orden. Los bloques de órdenes se pueden pegar en `zsh` o `bash`, desde la raíz del repositorio. Las palabras en mayúsculas como `HUELLA_SIN_ESPACIOS` se sustituyen antes de pegar. Donde un bloque termina en `PARAR`, algo falló: no se sigue. Lo que se publica en Maven Central **no se puede borrar ni cambiar** ([inmutabilidad](https://central.sonatype.org/publish/requirements/immutability/)): un fallo se corrige con otra versión.

Estado de partida: el repositorio es privado, `main` es la rama por defecto y solo tiene el commit inicial, y la protección de ramas no está disponible mientras sea privado (ADR-031).

## 0. Antes de empezar

- [ ] La tarea 9.1 (PLAN.md §7) está fusionada en `develop`. **No se publica sin ella.**
- [ ] Publicar en el repositorio de GLIDE la petición de que publiquen la huella de su clave, ya redactada ([ADR-032](adr/032-aceptacion-valkey-glide-2-6-0.md)). No bloquea la publicación.

## 1. Cuenta en Central Portal

- [ ] Entrar en [central.sonatype.com](https://central.sonatype.com) con la cuenta de GitHub `edgar2701`.
- [ ] En *Namespaces*, comprobar que `io.github.edgar2701` aparece verificado. Central suele concederlo solo al entrar con GitHub ([namespaces](https://central.sonatype.org/register/namespace/)); si no, se añade y se verifica allí. Ese es el grupo con el que se publica (`io.github.edgar2701:smart-cache`); el paquete del código, `io.github.edgar2701.smartcache`, no interviene.

No hace falta *token* de Central: la subida es por la web. Si algún día se usa la API, el *token* va en `~/.gradle/gradle.properties` o en un gestor de secretos, nunca en el repositorio.

## 2. Clave GPG

Central no admite firmar con subclaves ([requisitos de GPG](https://central.sonatype.org/publish/requirements/gpg/)): se firma con la clave primaria.

- [ ] Crear una clave sin subclave de firma, con contraseña:

  ```
  gpg --quick-gen-key "Edgar <12528422+edgar2701@users.noreply.github.com>" rsa4096 sign,cert 2y
  gpg --fingerprint 12528422+edgar2701@users.noreply.github.com
  ```

- [ ] Guardar fuera del equipo una copia de la clave privada y el certificado de revocación (`gpg` lo deja en `openpgp-revocs.d`, dentro de su directorio).
- [ ] Publicar la clave y comprobar que se puede descargar. `FPR` es la huella sin espacios:

  ```
  FPR=HUELLA_SIN_ESPACIOS
  gpg --keyserver hkps://keyserver.ubuntu.com --send-keys "$FPR"
  gpg --keyserver hkps://keyserver.ubuntu.com --recv-keys "$FPR"
  ```

Dónde van las credenciales: la clave privada, solo en el llavero de `gpg`; la contraseña, en `gpg-agent` (se pide al usarla). En `~/.gradle/gradle.properties` puede ir `signing.gnupg.keyName=<huella>!`, que no es secreto. Nada de esto va al repositorio.

## 3. Huella y fecha, en `develop`

Van **antes** del PR a `main`: así la etiqueta `v0.1.0` contiene la huella, la huella es pública antes que los artefactos y `main` recibe un solo PR. No cambia ningún artefacto: `SECURITY.md` no entra en los JAR.

- [ ] Fusionar en `develop` la rama de la tarea 9.
- [ ] En una rama nueva: sustituir `<PGP-FINGERPRINT-PENDING>` de `SECURITY.md` por la huella, quitar el párrafo que avisa de que es un hueco y poner la fecha en `## [0.1.0]` de `CHANGELOG.md` (`## [0.1.0] - AAAA-MM-DD`). PR a `develop`.

## 4. Antes de hacer público el repositorio

Se hacen visibles **todas** las ramas, los PR, los comentarios, el historial y los registros de Actions.

- [ ] Los correos del historial son solo *noreply*: `git log --all --format='%ae %ce' | tr ' ' '\n' | sort -u`.
- [ ] Repasar que no hay secretos, rutas locales ni datos personales en ramas, PR y registros. `CLAUDE.md`, `PLAN.md` y los ADR quedan a la vista.
- [ ] La cuenta tiene 2FA.

## 5. Hacer público y proteger

Sin pausas entre hacerlo público y proteger las ramas.

- [ ] *Settings → General → Change visibility → Public*.
- [ ] *Settings → Advanced Security* (o *Code security*): activar **Private vulnerability reporting** (`SECURITY.md` depende de él), *Secret scanning* y *Push protection*, *Dependabot alerts*. No activar el *default setup* de *code scanning*: CodeQL ya está en `ci.yml`.
- [ ] *Settings → Actions → General*: *Workflow permissions* en solo lectura; *Fork pull request workflows*: exigir aprobación a todos los colaboradores externos.
- [ ] *Settings → General → Pull Requests*: dejar *squash merging* y *merge commits*, y quitar *rebase merging*. Los *merge commits* se quitan después del paso 6.
- [ ] *Settings → Rules → Rulesets*, ruleset de `main`: exigir PR (0 aprobaciones), checks requeridos `ci` y `DCO`, bloquear *force push* y borrado, sin *bypass*. `DCO` se puede elegir cuando haya corrido una vez (paso siguiente).
- [ ] Ruleset de etiquetas `v*`: restringir actualización y borrado, sin *bypass*.
- [ ] Instalar la app DCO2 en el repositorio. Comprobar cómo trata las direcciones *noreply* (ver `CONTRIBUTING.md`).
- [ ] PR de prueba a `main` (ADR-031, prueba 1): `ci` y `DCO` bloquean hasta pasar y no hay *bypass*. Se cierra sin fusionar si no trae nada útil.

`codeql` y `dependency-review` se omiten en repositorios privados: **su primera ejecución es ahora** y `ci` depende de ellos. Si fallan, se arreglan en `develop` antes del paso 6. Con la verificación de dependencias, los PR de Dependabot para Gradle fallan hasta regenerar las sumas.

### Comprobaciones (ADR-031)

Estas comprobaciones sustituyen a `scripts/verify-repo-protection.sh`, que no existe (ADR-031):

```
R=repos/edgar2701/smart-cache
gh api $R --jq '{visibility, security_and_analysis, allow_squash_merge, allow_merge_commit, allow_rebase_merge}'
gh api $R/rulesets --jq '.[] | {id, name, target, enforcement}'
gh api $R/private-vulnerability-reporting
gh api -i $R/vulnerability-alerts
gh api $R/actions/permissions/workflow
gh api $R/actions/permissions/fork-pr-contributor-approval
```

Esperado: `private-vulnerability-reporting` da `enabled` a `true`; `vulnerability-alerts` responde 204; `workflow` da `default_workflow_permissions` a `read`. Después, una vez por cada `id` de ruleset, para ver reglas, referencias y que `bypass_actors` está vacío:

```
RULESET_ID=NUMERO_DEL_RULESET
gh api repos/edgar2701/smart-cache/rulesets/$RULESET_ID
```

- [ ] Anotar el resultado en ADR-031. Sus menciones a ADR-006 y ADR-008 son del plan anterior: esos ADR ya no existen.
- [ ] Actualizar «Status of the DCO check» de `CONTRIBUTING.md`.

## 6. PR `develop` → `main`

- [ ] En *Settings → Emails* de la cuenta, *Keep my email addresses private*, para que el commit de fusión use la dirección *noreply*.
- [ ] Abrir el PR, esperar `ci` y `DCO`, y fusionar con *merge commit*, para conservar la historia, dejando `Signed-off-by` en el mensaje. Es una excepción a la regla de *squash*, solo para este PR.
- [ ] *Settings → General → Pull Requests*: quitar *merge commits*.

## 7. Construir y firmar el *bundle*

En `main`, con Docker en marcha y JDK 21. El bloque se detiene si hay cambios sin confirmar, si `SECURITY.md` aún tiene el hueco de la huella o si falla algo:

```
git switch main && git pull --ff-only &&
  test -z "$(git status --porcelain)" &&
  ! grep -q PGP-FINGERPRINT-PENDING SECURITY.md &&
  git rev-parse HEAD &&
  ./gradlew --no-build-cache clean build checkKotlinAbi valkeyTest functionalTest "-Psigning.gnupg.keyName=" &&
  ./gradlew --no-build-cache :smart-cache:publishAllPublicationsToReleaseStagingRepository "-Psigning.gnupg.keyName=" &&
  release/consumer-check/run.sh 0.1.0 build/release/repository &&
  echo "LISTO PARA FIRMAR" || echo "PARAR"
```

- [ ] Anotar el *hash* que imprime `git rev-parse`: es el commit de la etiqueta.

`--no-build-cache` obliga a generar en esta máquina lo que se publica, sin reutilizar salidas de la caché de Gradle.

`-Psigning.gnupg.keyName=` (vacío) deja estos pasos sin firmar aunque la clave esté en `~/.gradle/gradle.properties`; si no, intentarían firmar antes de desbloquear `gpg-agent`.

Después se firma. Desde Gradle, `gpg` no puede pedir la contraseña en la terminal, así que se desbloquea antes (o se instala `pinentry-mac`). Si falla con `Inappropriate ioctl for device`, el agente no tenía la contraseña. El `!` de `KEY` obliga a firmar con esa clave exacta, la primaria.

```
FPR=HUELLA_SIN_ESPACIOS
KEY="$FPR"'!'
export GPG_TTY=$(tty)
echo prueba | gpg --local-user "$KEY" --clearsign > /dev/null &&
  ./gradlew --no-build-cache releaseBundle "-Psigning.gnupg.keyName=$KEY" &&
  release/verify-signatures.sh build/release/smart-cache-0.1.0-bundle.zip &&
  unzip -l build/release/smart-cache-0.1.0-bundle.zip &&
  cp build/release/smart-cache-0.1.0-bundle.zip "$HOME/" &&
  echo "BUNDLE LISTO" || echo "PARAR"
```

`release/verify-signatures.sh` comprueba que los cinco ficheros del *bundle* están firmados con la clave primaria cuya huella publica `SECURITY.md`. **No subir un ZIP que no haya pasado esta comprobación.**

El ZIP tiene 20 ficheros en `io/github/edgar2701/smart-cache/0.1.0/`: `.pom`, `.module`, `.jar`, `-sources.jar` y `-javadoc.jar`, cada uno con `.asc`, `.md5` y `.sha1`. Sin `maven-metadata.xml`. El bloque deja una copia en la carpeta personal.

## 8. Subir y publicar

- [ ] En [Deployments](https://central.sonatype.com/publishing/deployments), *Publish Component* y subir el ZIP ([subida por la web](https://central.sonatype.org/publish/publish-portal-upload/)).
- [ ] Esperar el estado *Validated* y revisar coordenadas, ficheros y POM. Si algo está mal, *Drop*: aún no hay nada publicado.
- [ ] *Publish*. **Es irreversible.** Tarda un rato en aparecer en Maven Central.

## 9. Verificar

Cuando la versión esté en Maven Central. Descarga lo publicado en un directorio temporal, comprueba el firmante y usa la librería desde el proyecto externo:

```
D=$(mktemp -d)
B=https://repo1.maven.org/maven2/io/github/edgar2701/smart-cache/0.1.0
( cd "$D" && for s in .pom .module .jar -sources.jar -javadoc.jar; do
    curl -fsSO "$B/smart-cache-0.1.0$s" && curl -fsSO "$B/smart-cache-0.1.0$s.asc" || exit 1
  done ) &&
  release/verify-signatures.sh "$D" &&
  release/consumer-check/run.sh 0.1.0 central &&
  echo "PUBLICADO Y VERIFICADO" || echo "PARAR"
```

## 10. Etiqueta

`COMMIT` es el *hash* anotado en el paso 7.

```
FPR=HUELLA_SIN_ESPACIOS
KEY="$FPR"'!'
COMMIT=HASH_DEL_PASO_7
export GPG_TTY=$(tty)
git tag -s v0.1.0 -u "$KEY" -m "smart-cache 0.1.0" "$COMMIT" &&
  git verify-tag v0.1.0 &&
  git push origin v0.1.0
```

- [ ] Crear la *release* de GitHub desde la etiqueta, con la entrada del `CHANGELOG.md` (opcional).

Si algo falla antes del paso 8, se corrige por el flujo normal (`develop` → `main`) y se repite desde el paso 6 o 7. No se crea la etiqueta hasta que la versión esté publicada y verificada.

## La siguiente versión: `develop` → `main` otra vez

Desde que un PR a `main` se fusiona con *squash*, `main` y `develop` dejan de compartir la historia de esa versión: el siguiente PR directo de `develop` a `main` da conflictos en todo lo que se vuelva a tocar. Se abre el PR desde una rama que parte de `main` y lleva el contenido exacto de `develop`.

Vale mientras `main` solo reciba el *merge commit* de 0.1.0 y estos *squash*. Si `main` tiene algo más (por ejemplo, un PR de Dependabot fusionado allí), el bloque se detiene: primero se lleva ese cambio a `develop` y se compara a mano. Con el árbol limpio, porque `read-tree` descarta los cambios sin confirmar:

```
git fetch origin --tags &&
  test -z "$(git status --porcelain)" &&
  git diff --quiet v0.1.0 origin/main &&
  git switch -c release/0.2.0 origin/main &&
  git read-tree -u --reset origin/develop &&
  git commit -s -m "chore(release): 0.2.0" &&
  git diff --quiet HEAD origin/develop &&
  echo "RAMA LISTA" || echo "PARAR"
```

Después, PR de `release/0.2.0` a `main`, como en el paso 6.
