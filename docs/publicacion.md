# Publicar 0.1.0: pasos manuales

Esta lista la ejecuta Edgar, en este orden. Lo que se publica en Maven Central **no se puede borrar ni cambiar** ([inmutabilidad](https://central.sonatype.org/publish/requirements/immutability/)): un fallo se corrige con otra versión.

Estado de partida: el repositorio es privado, `main` es la rama por defecto y solo tiene el commit inicial, y la protección de ramas no está disponible mientras sea privado (ADR-031).

## 0. Decisiones antes de empezar

- [ ] Identidad de la clave de GLIDE: no contrastada con una fuente oficial. Aceptar el riesgo o no publicar ([ADR-032](adr/032-aceptacion-valkey-glide-2-6-0.md)).
- [ ] Firmas PGP de las dependencias: la decisión D las quitó «hasta preparar la publicación». Hoy el build solo verifica sumas SHA-256. Confirmar que 0.1.0 sale así.
- [ ] Versiones de las dependencias: se publica con las actuales salvo que se decida otra cosa.

## 1. Cuenta en Central Portal

- [ ] Entrar en [central.sonatype.com](https://central.sonatype.com) con la cuenta de GitHub `edgar2701`.
- [ ] En *Namespaces*, comprobar que `io.github.edgar2701` aparece verificado. Central suele concederlo solo al entrar con GitHub ([namespaces](https://central.sonatype.org/register/namespace/)); si no, se añade y se verifica allí. El grupo `io.github.edgar2701.smartcache` queda debajo.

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
  FPR=<huella>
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
- [ ] *Settings → General → Pull Requests*: permitir *squash merging* y quitar los demás.
- [ ] *Settings → Rules → Rulesets*, ruleset de `main`: exigir PR (0 aprobaciones), checks requeridos `ci` y `DCO`, bloquear *force push* y borrado, sin *bypass*. `DCO` se puede elegir cuando haya corrido una vez (paso siguiente).
- [ ] Ruleset de etiquetas `v*`: restringir actualización y borrado, sin *bypass*.
- [ ] Instalar la app DCO2 en el repositorio. Comprobar cómo trata las direcciones *noreply* (ver `CONTRIBUTING.md`).
- [ ] PR de prueba a `main` (ADR-031, prueba 1): `ci` y `DCO` bloquean hasta pasar y no hay *bypass*. Se cierra sin fusionar si no trae nada útil.

`codeql` y `dependency-review` se omiten en repositorios privados: **su primera ejecución es ahora** y `ci` depende de ellos. Si fallan, se arreglan en `develop` antes del paso 6. Con la verificación de dependencias, los PR de Dependabot para Gradle fallan hasta regenerar las sumas.

### Comprobaciones (ADR-031)

El ADR-031 pide `scripts/verify-repo-protection.sh`, que **no existe**. En su lugar, comprobar a mano:

```
R=repos/edgar2701/smart-cache
gh api $R --jq '{visibility, security_and_analysis, allow_squash_merge, allow_merge_commit, allow_rebase_merge}'
gh api $R/rulesets --jq '.[] | {id, name, target, enforcement}'
gh api $R/rulesets/<id>                      # para cada uno: reglas, refs, bypass_actors vacío
gh api $R/private-vulnerability-reporting    # enabled: true
gh api -i $R/vulnerability-alerts            # 204
gh api $R/actions/permissions/workflow       # default_workflow_permissions: read
gh api $R/actions/permissions/fork-pr-contributor-approval
```

- [ ] Anotar el resultado en ADR-031. Sus menciones a ADR-006 y ADR-008 son del plan anterior: esos ADR ya no existen.
- [ ] Actualizar «Status of the DCO check» de `CONTRIBUTING.md`.

## 6. PR `develop` → `main`

- [ ] En *Settings → Emails* de la cuenta, *Keep my email addresses private*, para que el commit del *squash* use la dirección *noreply*.
- [ ] Abrir el PR, esperar `ci` y `DCO`, y fusionar con *squash* dejando `Signed-off-by` en el mensaje.

## 7. Construir y firmar el *bundle*

En el commit de `main` que se va a publicar, con Docker en marcha, JDK 21 y el árbol limpio:

```
git switch main && git pull --ff-only
git status --porcelain                # sin salida
git rev-parse HEAD                    # anotarlo: es el commit de la etiqueta
./gradlew clean build checkKotlinAbi valkeyTest functionalTest
./gradlew :smart-cache:publishAllPublicationsToReleaseStagingRepository
release/consumer-check/run.sh 0.1.0 build/release/repository
```

Después se firma. `gpg-agent` debe poder pedir la contraseña: desde Gradle no puede usar la terminal, así que se desbloquea antes (o se instala `pinentry-mac`). Si falla con `Inappropriate ioctl for device`, el agente no tenía la contraseña.

```
FPR=<huella>
KEY="$FPR"'!'                         # «!»: firmar con esa clave exacta, la primaria
export GPG_TTY=$(tty)
echo prueba | gpg --local-user "$KEY" --clearsign > /dev/null
./gradlew releaseBundle "-Psigning.gnupg.keyName=$KEY"
unzip -l build/release/smart-cache-0.1.0-bundle.zip
```

El ZIP tiene 20 ficheros en `io/github/edgar2701/smartcache/smart-cache/0.1.0/`: `.pom`, `.module`, `.jar`, `-sources.jar` y `-javadoc.jar`, cada uno con `.asc`, `.md5` y `.sha1`. Sin `maven-metadata.xml`.

- [ ] Guardar una copia del ZIP fuera de `build/`.

## 8. Subir y publicar

- [ ] En [Deployments](https://central.sonatype.com/publishing/deployments), *Publish Component* y subir el ZIP ([subida por la web](https://central.sonatype.org/publish/publish-portal-upload/)).
- [ ] Esperar el estado *Validated* y revisar coordenadas, ficheros y POM. Si algo está mal, *Drop*: aún no hay nada publicado.
- [ ] *Publish*. **Es irreversible.** Tarda un rato en aparecer en Maven Central.

## 9. Verificar

```
mkdir verificacion && cd verificacion
B=https://repo1.maven.org/maven2/io/github/edgar2701/smartcache/smart-cache/0.1.0
for s in .pom .module .jar -sources.jar -javadoc.jar; do
  f=smart-cache-0.1.0$s
  curl -fsSO "$B/$f" && curl -fsSO "$B/$f.asc" && gpg --verify "$f.asc" "$f"
done
```

- [ ] Cinco firmas correctas, con la huella de `SECURITY.md`.
- [ ] En el directorio del repositorio: `release/consumer-check/run.sh 0.1.0 central`.

## 10. Etiqueta

```
git tag -s v0.1.0 -u "$KEY" -m "smart-cache 0.1.0" <commit anotado en el paso 7>
git push origin v0.1.0
```

- [ ] Crear la *release* de GitHub desde la etiqueta, con la entrada del `CHANGELOG.md` (opcional).

Si algo falla antes del paso 8, se corrige por el flujo normal (`develop` → `main`) y se repite desde el paso 6 o 7. No se crea la etiqueta hasta que la versión esté publicada y verificada.
