# versionCode: regla

**Cada APK que sale de nuestras manos (release, rc, build de prueba enviada a testers) lleva un `versionCode` único y mayor que todos los anteriores.** Nunca se reutiliza, aunque la build anterior se descarte.

## Por qué

Android decide si una APK es «más nueva» solo por el `versionCode`. Dos APK distintas con el mismo número:
- no se pueden instalar una encima de otra en orden (Android ve la segunda como la misma versión y puede negarse o no ofrecer la actualización);
- Play Console rechaza subir un `versionCode` ya usado, así que el día que la app vaya a Play estos huecos molestan;
- un informe de errores con `versionCode=83` no dice de qué APK viene.

## El caso que lo motivó (no se reescribe la historia)

| versionCode | APK |
|---|---|
| 83 | `v2.5.1-rc4` (commit `972a8a7e`, build de prueba) |
| 83 | `v2.5.1` estable (tag `v2.5.1`, commit `b1f5af82`) |
| 84 | `prerelease/v2.5.2-test` |

Las dos 83 ya están publicadas y se quedan así. Al leer un registro con `versionCode=83`, usar el `git=<hash>` del log para saber cuál es.

## Qué número usar ahora

**La siguiente build publicada, de prueba o estable, usa 85 o más.** El 84 ya está cogido por `prerelease/v2.5.2-test`.

## Cómo aplicarlo

1. Antes de publicar, mirar el mayor `versionCode` usado en *todas* las ramas publicadas (`release/*`, `prerelease/*`, tags) y sumar 1:
   `git grep -h "versionCode = " $(git for-each-ref --format='%(refname)' refs/remotes/origin/release refs/remotes/origin/prerelease refs/tags) -- app/build.gradle.kts | sort -t= -k2 -n | tail -1`
2. Subirlo en el mismo commit que prepara la build, con el número en el mensaje.
3. Una rc que pasa a estable **sin cambios de código** también sube de número: la estable es otra APK (otra firma de build, otro `versionName`).
4. El reloj (`wear/`, hoy con `versionCode = 2` fijo) debería seguir la misma regla con su propio contador cada vez que cambie su APK.
