# Manual de Upstack

El manual completo, en español: qué hace cada opción, qué comando ejecuta y por qué funciona
así. La portada del proyecto, con las capturas, es el [README](../README.md); compilar,
probar, versionar y publicar están en [`development.md`](development.md).

**Índice:** [Qué hace](#qué-hace) · [Requisitos para usarlo](#requisitos-para-usarlo) ·
[Decisiones](#decisiones)

Upstack es un plugin de IntelliJ IDEA para trabajar con **stacked pull requests de GitHub**
desde el IDE. Es una interfaz visual sobre `gh stack` (extensión
[github/gh-stack](https://github.com/github/gh-stack)) y `gh pr`. Cada botón ejecuta el mismo
comando que escribirías en la terminal, así que se puede alternar entre IDE y terminal en
cualquier momento.

## Qué hace

**Ventana Stacks** (a la derecha):

- La pila como un grafo, desde la capa superior hasta el trunk. Por capa: rama, número de
  PR, estado (draft, listo, fusionado, en cola, cerrado o sin PR), título, tamaño
  (`+120 −30`), labels, decisión de review y CI. También indica la rama actual (HEAD), las
  capas que necesitan rebase, los PRs cuya base en GitHub no es la capa de debajo
  (*Wrong base*) y los que GitHub no puede fusionar sin conflictos (*Conflicts*) o sin
  ponerse al día con su base (*Behind*).
- Barra: refrescar, **fusionar**, **cerrar**, **nueva pila**, **añadir capa encima**,
  **publicar como drafts**, **publicar listos para revisión**, **sync**, **rebase**
  (desplegable: upstack desde la capa actual, pila entera, downstack y capas entre sí) y
  ajustes. Fusionar y cerrar van justo tras refrescar para que no se pierdan en el desborde
  (›) cuando la ventana es estrecha.
- **Refresco**: la pila se relee cuando git cambia (rama, commits o refs), al volver a la
  ventana, al terminar cada comando y con *Refresh*. Además, mientras la pestaña *Stack* está
  en pantalla, se relee sola cada 60 segundos (`gh stack view --json` y el estado de los PRs
  con `gh api graphql`), para que lleguen las revisiones, los checks que terminan y lo hecho
  fuera del IDE. Nunca mientras corre un comando, y cuenta desde la última lectura. El
  intervalo se cambia en *Settings | Version Control | Upstack*, *Refresh the stack every*: 0
  lo apaga; si no, como mínimo 10 segundos.
- Menú de cada capa (clic derecho sobre ella): solo lo de esa capa. En la lista de pilas,
  el menú de cada pila: cerrarla (*Close Stack…*) o, si ya no tiene ramas, olvidarla o
  recrearla. Checkout, **ver los
  cambios de la capa** (*Show Layer Changes*: lo que añade sobre la de debajo, leído con git en la misma vista que los de un PR, aunque aún no lo tenga),
  abrir su PR en el IDE o en el navegador, copiarlo, **ver sus checks** (*Show Checks*), **sus cambios** (*Show Pull Request Changes*) y **sus conversaciones** (*Show Review Threads*), **rebase upstack desde aquí**, **fusionar hasta aquí**, **cambiar la base del PR** a la capa
  de debajo cuando no coincide, **marcar listo / volver a draft**,
  **labels…** y **marcar como capa final** (`stack-final`). Clic derecho fuera de las filas
  o sobre la base: lo de toda la pila (añadir capa, publicar, fusionar y cerrar).
- **Checks de un PR**: pulsar la pastilla *Checks* de una capa (o *Show Checks* en su menú) abre
  la pestaña *Checks* de la página de su PR, como una ejecución en GitHub: a la izquierda todos los checks de su PR
  (los que fallan primero, agrupados por estado, con quién los lanza y cuánto tardaron) y a la
  derecha el seleccionado. Se leen al abrirla (`gh pr checks`), no en cada refresco; *Refresh*
  los vuelve a leer.
  - En un check de GitHub Actions, los pasos de su job (`gh run view <run> --json jobs`), cada
    uno con su icono y su duración. Al pulsar un paso se despliegan sus líneas del log
    (`gh run view --job <job> --log`), sin horas ni colores, numeradas como en GitHub y con los
    errores en rojo. El paso que falló se abre solo, y sus errores salen arriba, cada uno con
    un enlace a su paso. gh ya no dice de qué paso es cada línea: se reparten por las marcas
    del runner (`Run …`, `Post job cleanup.`, `Cleaning up orphan processes`) dentro de las
    horas de cada paso.
  - *Copy failure* (y el botón de copiar de cada paso): copia el PR, el check, el paso, sus
    errores y su log, listo para pegar. En un check de otra app, *Copy* copia lo que esa app
    publica; se ve ahí mismo, y el detalle completo está en su página.
  - *Re-run*: vuelve a lanzar los jobs que fallaron (y los cancelados) de esa ejecución, no
    los que pasaron (`gh run rerun <run> --failed`), y relee los checks y la pila. **Solo
    los checks de GitHub Actions se pueden relanzar desde aquí**: los de otras apps (Vercel,
    CircleCI…) solo los relanza la app que los creó, y lo dice en vez del botón
    («Only Vercel can re-run it»). Necesita permiso de escritura en el repositorio; si GitHub
    lo rechaza, sale el error de gh.
  - *Re-run this job*: solo ese job, haya fallado o no. *Stop the run*: cancela los que no han
    terminado, tras confirmarlo. GitHub no repite nada hasta que la ejecución termina: mientras, las
    opciones de repetir salen apagadas y lo dicen.
  - *Open on GitHub*: la página del check en el navegador.
- **Show Pull Request Changes** enseña los cambios del PR, en la pestaña *Changes* de su página. Arriba, los archivos: su estado (**M**, **A**, **D**, **R**), su
  carpeta y sus líneas, con un filtro; *Files* los pliega. Debajo, el diff del elegido.
  - *Viewed* (o Espacio en la lista) lo marca como visto en GitHub y pasa al siguiente sin ver. Un
    punto es que cambió después de verlo: GitHub quita la marca.
  - La barra del diff cambia entre una y dos columnas, y entre el archivo entero y solo lo que
    cambia; el IDE lo recuerda. F7 y Mayús+F7 van al cambio siguiente y al anterior.
  - Cada conversación sale bajo su línea, con dos columnas; un clic la abre ahí mismo, para
    responderla o resolverla. *Next conversation* va a la siguiente sin resolver, también en otros
    archivos. Las que no tienen línea aquí están en el enlace de abajo.
  - *Comment…* comenta en la línea del cursor, o en las seleccionadas, del lado en el que estés. El **+**
    del margen hace lo mismo en la línea del ratón, y solo sale donde GitHub lo admite: las líneas que
    cambian y las tres de alrededor. *Suggest a change* escribe esas líneas en el comentario.
  - *Add to Review* lo deja esperando bajo su línea: se guarda en este proyecto y nadie más lo ve.
    *Submit Review…* los envía todos juntos, con tu veredicto, en una ventana que deja leer y comentar mientras está abierta; *Send Now* envía solo ese. Tras commits
    nuevos sigue a sus líneas; si ya no están, hay que descartarlo para enviar la revisión.
  - Si cambió algo desde tu última revisión, arriba dice en cuántos archivos. *See Only That* deja solo esos, contra lo que
    revisaste, también tras un rebase; ahí no se comenta, porque GitHub solo lo admite sobre el total. Responder no cuenta como
    revisión. Si ese commit ya no está en GitHub, lo dice.
  - Los archivos se leen en segundo plano, hasta diez por petición; el que abres va primero.
  - *Open in editor* sale si la rama del PR está puesta en este repositorio.
- **Pestaña Pull Requests**: los PRs del repositorio en tarjetas, con búsqueda, filtros (estado,
  autor, label, asignado y review, con *Waiting for my review* para los que esperan la tuya), orden por fecha y
  *Load more*. El estado, el orden y el filtro de review se recuerdan en cada proyecto. Doble clic o Intro abre el PR en su
  propia pestaña del editor.
- **Clic derecho sobre una tarjeta**: abrir la página, revisar cambios y checks, *Merge…*,
  *Submit Review…*, checkout de la rama o de la pila, submenús *Edit* (título, labels, reviewers,
  assignees) y *Copy* (enlace, rama, comentarios), abrir en el navegador, draft / ready y *Close
  Pull Request…*. *Merge…* usa `gh pr merge` (con auto-merge opcional); un PR apilado usa
  `gh stack merge`, que fusiona también todos los de debajo. Un draft o un PR con conflictos sale
  deshabilitado y dice por qué. Fusionar y cerrar siempre confirman antes.
- **La página de un PR, en una pestaña del editor, como en GitHub**: arriba, título, estado, posición en la pila,
  ramas y tamaño (al pulsarlo se abren los cambios) y *Submit Review…*. Debajo, un resumen de lo
  que falta para el merge, con un botón para lo que toca hacer (marcarlo como listo, ver el check que falla o las
  conversaciones, pedir o enviar una revisión, actualizar la rama, pasar a ella o *Merge pull request*; apagado, dice por
  qué) y tres recuadros (*Checks*, *Comments* y
  *Approvals*) que se despliegan al pulsarlos. Siguen la descripción y los comentarios, revisiones
  y conversaciones por fecha, con filtros (todos, sin resolver, los tuyos), y a un lado
  revisores, asignados, labels, proyectos, milestone, issues, despliegues y las acciones del PR.
  Ese lateral se pliega entero con *Details*, y *Activity* también por separado; se recuerda para los demás PRs.
  Revisores, asignados, milestone y labels se eligen igual: buscar, flechas, e Intro o Espacio para marcar.
  Desde ahí se comenta, responde, resuelve, reacciona, revisa, cierra, reabre, archiva o bloquea. El lápiz
  convierte la descripción, o un comentario tuyo, en su editor: ⌘↩ guarda y Escape sale.
  Sus pestañas *Changes*, *Checks* y *Threads* tienen los cambios, los checks y las conversaciones
  de revisión; no leen nada hasta que se abren.
  La primera vez aparece por partes, según llega cada una. Al cerrarla y volver a abrirla se ve al momento lo que tenía:
  si se leyó hace un momento no pregunta nada; si no, pregunta si cambió algo y solo entonces lee de nuevo.
  Mientras se ve, pregunta a GitHub cada 30 segundos si cambió algo, y solo entonces lee lo demás (y
  entera cada cinco minutos, o con *Refresh*, abajo, que también relee la pestaña abierta). Oculta, o con la IDE sin el foco, no pregunta nada. Lo que
  se está escribiendo no se pierde, y si una lectura falla se queda lo último leído. Las imágenes salen
  como enlaces, no se pueden subir archivos, y los proyectos se cambian en
  GitHub. Para ver los proyectos, `gh` necesita permiso: `gh auth refresh -s read:project`.
- **La pila de un PR, como en GitHub**: un PR apilado enseña su posición (**1/4**, contando desde
  la base) en su tarjeta. Al pulsarla salen todas las capas, la de arriba primero
  y la rama base al final; con las flechas e Intro, o con un clic, se hace checkout de la rama
  de la elegida. Se lee de GitHub (si ya se había leído, se ve al momento mientras tanto): vale para pilas que no están en local y para
  capas que la lista no ha cargado u oculta un filtro. Una rama local cambia con el checkout del
  IDE; una que aún no está la trae `gh pr checkout`. Si el servidor no tiene pilas (un GitHub Enterprise anterior), la lista se vuelve a
  pedir sin esos campos y las tarjetas salen sin posición.
- **Issues** lista los *issues* del repositorio: abiertos y cerrados con cuántos hay, los fijados primero, y vistas (*Assigned
  to me*, *Created by me*, *Mentions me*, *No assignee*, *Without a pull request*, *Recently updated*; con los estados de GitHub,
  *Planned or in progress* y *Backlog*). Busca GitHub, en todos y también en sus comentarios, y admite sus filtros
  (ver abajo). `#12` e Intro abre ese *issue* o PR. No se lee nada hasta abrir la pestaña; después se
  refresca con el mismo intervalo que la pila.
- **La búsqueda de *issues* habla el lenguaje de GitHub** y se completa al escribir: el nombre del filtro y después sus valores.
  Flecha abajo o Ctrl+Espacio lo enseñan todo; las flechas eligen, Tab o Intro ponen el elegido, Esc cierra. Sin nada elegido, Intro
  busca. Los valores son los de tu repositorio (se leen la primera vez que hacen falta): labels, personas, milestones, tipos, estados,
  proyectos (piden el permiso `read:project`), equipos y campos de la organización (`field.Priority:High`). Con comas, cualquiera de
  varios (`label:bug,ui`); con `-` delante, los que no; `OR` y paréntesis también valen, siempre dentro del repositorio. Un filtro a
  medio escribir no busca nada todavía, y uno que GitHub no tiene se nombra, con un clic para buscarlo como texto.
- **Los filtros de la lista escriben en la búsqueda** (autor, asignado, label, tipo, estado, milestone, orden y *More*), y
  enseñan lo que ella dice: da igual por dónde lo pongas. *Group by* junta lo que ya está cargado y no pide nada.
- **Views** tiene las vistas hechas y las tuyas. *Save This View…* guarda vista, búsqueda y grupos con un nombre, en este proyecto y
  para ese repositorio; las que se guardan en GitHub no se pueden leer desde fuera. *Copy as GitHub Search* copia la búsqueda entera.
- **La página de un *issue*** se abre en el editor con doble clic o Intro. *Overview* tiene la descripción, los comentarios y
  lo principal que pasó entre ellos; *Activity*, todo, lo último primero. Al lado: personas, labels, milestone, los PRs que lo
  cierran, a cuál pertenece, sus sub-issues, qué lo bloquea y a cuáles bloquea. Se comenta, se cita, se edita, se cierra
  (como hecho, como no previsto o como duplicado de otro) y se reabre. El engranaje de cada propiedad la cambia ahí mismo; solo se
  escribe la diferencia, se ve al momento y vuelve atrás si GitHub no la acepta. Un estado de los que cierran cierra el *issue*.
  El engranaje de *Part of*, *Sub-issues*, *Blocked by*, *Blocks* y *Related* añade otro, y *⋮* en cada uno lo saca o cambia su
  orden. *Relate to Another Issue…* tiene todas juntas. Antes de atar un padre o un sub-issue se lee de qué es parte cada uno.
- ***Stack from Its Sub-Issues…*** está en el engranaje de *Sub-issues*. Propone una capa por cada sub-issue abierto; se quitan, se
  renombran y se ordenan (la de abajo entra primero). Cada capa queda para su *issue* y todas para el padre: *Publish* lo escribe.
- ***Arrange the Checks…*** (✓ junto al lápiz de la descripción) lista las casillas: cada una se sube, se baja, se borra, tiene otra
  debajo o se convierte en un *issue*. La descripción se vuelve a leer antes de cambiarla; si esa casilla ya no está, se avisa.
- ***Work*** junta lo que hay para un *issue*: los PRs que lo cierran o lo nombran, las ramas enlazadas en GitHub, las que se
  empezaron aquí para él y las que llevan su número en el nombre (*by its name*). Las de una pila van juntas, con cuál lo cierra.
  *It Is for This Issue* y *It Is Not for This Issue* lo corrigen; solo lo sabe este ordenador.
- ***Start Work…*** está en esa pestaña, al lado de la página y en el menú de la lista. Crea una capa sobre la pila que se ve, una
  pila nueva o una rama suelta (que también puede crearse en GitHub, enlazada). Después cambia el estado y la asigna; si GitHub
  rechaza algo de eso, la rama se queda y se avisa. *For an issue…*, en *New Stack* y *Add Layer*, hace lo mismo con el nombre.
- **En *Publish***, *Issues* dice qué cierra cada uno: *with the whole stack* (lo cierra la última capa y las demás lo nombran con
  `Part of #N`), una capa, *part of it* o nada. Cambia también las descripciones de los PRs que ya existían, leyéndolas antes;
  si no se pueden leer, no se publica nada. La elección se recuerda para la próxima vez.
- **Un merge cierra *issues* solo cuando llega a la rama por defecto.** La ventana dice cuáles y cuáles esperan a otro PR; si unos
  segundos después sigue abierto alguno, sale un aviso sobre la pila con *Close #N*.
- **Las novedades** de tus *issues* (los que abriste, son tuyos, comentaste o te nombran) se leen cada dos minutos, solo con el
  IDE en primer plano. Nunca avisa de lo que haces tú ni de lo que escriben los bots. Se apaga en *Settings → Upstack*.
- ***New Issue…*** está junto a *Refresh* en la pestaña. Con plantillas en el repositorio, primero se elige una; las que son
  formularios se rellenan en su ventana, y *Next* enseña el texto antes de crearlo. Intro en el título pasa al texto y ⌘↩ lo crea. Lo escrito se guarda por repositorio: cerrar la
  ventana no lo pierde, *Discard* sí. El estado y los campos se ponen después, en su página.
- **Varios *issues* a la vez**: con ⇧ o ⌘ (Ctrl) se seleccionan varios y encima de la lista sale *Change…*, que también está en el
  clic derecho sobre uno de ellos. Los que GitHub rechaza se quedan seleccionados y el aviso dice por qué.
- **Proyectos**, al lado de la página, dice en cuáles está y su columna; un clic la cambia. `gh` necesita permiso para ellos:
  `gh auth refresh -s project`. Sin él se dice ahí, y el resto de la página sigue igual.
- ***More…*** tiene lo que se hace con un *issue* entero: adjuntar archivos, *Artifacts…*, *History of Edits…*, duplicar, fijar,
  bloquear, pasar a otro repositorio y borrar. Lo que no puedes hacer sale apagado con su motivo. Borrar no tiene vuelta atrás y pide
  el número.
- ***Labels…* y *Milestones…*** están en el menú de filtros de la lista. Borrar uno dice antes cuántos *issues* lo pierden.
- ***Go to Issue…*** se encuentra con doble Shift o *Find Action*, y se le puede poner un atajo en *Settings → Keymap*. Los *issues* no
  salen mezclados en los resultados de doble Shift: la forma antigua de añadirlos está obsoleta en el IDE y la nueva, sin terminar.
- **Siguen en GitHub**: convertir un *issue* en *discussion*, las vistas que se guardan allí, crear tipos, estados y campos de la
  organización, y los formularios del repositorio `.github` del dueño.
- **Ocultar un comentario** pide el motivo, como GitHub, y cualquiera puede desplegarlo. **Borrarlo** no se puede deshacer y por eso
  pregunta. **Fijar** uno lo pone el primero; solo hay uno fijado por *issue*.
- **Al guardar un texto se vuelve a leer antes**: si otra persona lo cambió, no se escribe nada, se avisa y *Compare* enseña los
  dos. Guardar otra vez deja el tuyo.
- **Las casillas de una descripción o de un comentario se marcan con un clic**, si puedes editar ese texto. Justo antes se
  vuelve a leer y solo cambia el carácter de esa casilla; varias seguidas van juntas. Si la línea ya no está o dice otra cosa, no
  se escribe nada y se avisa.
- **Los números abren aquí**: `#12`, `GH-12`, `owner/repo#12` y las direcciones de un *issue* o un PR del mismo GitHub. Solo en su
  línea de una lista enseñan también su título y su estado. Botón derecho: abrir aquí, *Open on GitHub* o *Copy Link*.
- **Una escritura a la vez**: comentar, responder, resolver y marcar casillas esperan a la que está en marcha. Fusionar, cerrar y
  rebase no esperan: avisan de qué está corriendo.
- **Show Review Threads** lista las conversaciones de revisión del PR una por una,
  agrupadas por archivo, primero las sin resolver (con filtros para las resueltas, todas, las
  desactualizadas y por texto). La seleccionada muestra su archivo y sus líneas, el código
  comentado con esas líneas marcadas y cada comentario como lo muestra GitHub (Markdown: negrita,
  `código`, listas, citas, enlaces; una imagen es un chip con su nombre y no se descarga nada),
  con las respuestas debajo del primero; una sugerencia se ve como diff. **Resolve conversation**
  / **Unresolve conversation** la marca en GitHub como su propio botón; sigue en la lista hasta
  que cambian los filtros. También se responde ahí. **Copy**
  copia un comentario, la conversación, todas las de su archivo o las marcadas (al abrir, las sin
  resolver), en Markdown con el PR, `ruta:líneas`, el código y los comentarios, listo para pegar
  en un asistente. Se abre desde una capa con PR y desde *Pull Requests*: clic derecho, el botón
  del detalle o el icono de comentarios de su tarjeta, que dice cuántas conversaciones tiene,
  como la lista del propio IDE. Lo único que cambia en GitHub es resolver o reabrir.
- **Cada opción explica lo que hace y el comando que ejecuta** al pasar el ratón: barra,
  menús, botones de las bandas y opciones de los diálogos. Los comandos llevan los datos
  reales (rama, URL del PR), cada uno en su bloque con fondo, y las URLs en azul; los
  enlaces de la ventana vacía lo enseñan debajo, en gris.
- **Rebase upstack**: tras cambiar una capa intermedia, lleva sus commits a las de encima
  sin fetch y sin tocar el trunk, así que solo salen los conflictos de ese cambio. Se ofrece
  al commitear desde el IDE en una capa que no es la cima (o se hace siempre, según los
  ajustes) y en la banda *needs rebase*, que distingue una capa atrasada (upstack) de la
  capa de abajo atrás del trunk (rebase de toda la pila).
- Al terminar un rebase, una banda ofrece **Push Stack** hasta que las ramas se suben (desde
  el plugin o desde la terminal). Llega con la lectura de la pila rebasada, la misma que quita
  la banda *needs rebase*: nunca salen las dos a la vez. El primer rebase de cada repositorio pregunta si
  activar **git rerere**, como gh-stack en la terminal, y guarda la respuesta en las mismas
  claves.
- **Conflictos guiados**: cuando un rebase se para, el diálogo de conflictos del IDE se abre
  solo. La banda dice en qué capa y en qué commit se paró y cuántos ficheros siguen en
  conflicto; cuando el IDE ya no ve ninguno, se vuelve azul con **Continuar**. *Abortar*
  pide confirmación: deshace también las capas ya rebasadas. La banda se va en cuanto
  *Continuar* o *Abortar* terminan, sin esperar a que se vuelva a leer la pila.
- **Pilas locales sin ramas** (se cerró el PR y se borró la rama a mano): se marcan
  *Branches deleted* y se pueden **olvidar** o **recrear sobre otra base**, recuperando el
  último commit de cada rama. Se pueden elegir varias en la lista (Mayúsculas o Cmd/Ctrl +
  clic) y olvidarlas todas a la vez (*Forget N Stacks*, una sola confirmación).
  *New Stack* también limpia antes los nombres que retienen.
- **Una capa sin rama dentro de una pila activa** (se borró a mano o al cerrar su PR):
  se marca *Branch deleted* (o *Only on origin*) y una banda avisa de que gh-stack no puede
  rebasar, sincronizar ni subir la pila sin ella. **Restore Branch** (o doble clic) la
  recrea desde el remoto o en su último commit conocido; **Remove From Stack…** la saca: la
  de arriba sin PR directamente, y cualquier otra recuperando la rama y con
  `gh stack modify` en la terminal, que una banda guía hasta que la capa sale.
- **Borrar la capa de arriba sin PR** (*Delete Layer…*): sale de la pila sin
  `gh stack modify`, con su rama local y, si se marca, la remota.
- **Renombrar la rama de una capa sin PR** (*Rename Branch…*), aquí y en GitHub si se subió,
  y **cambiar el título y la descripción de un PR** (*Edit Title and Description…*), por separado.
- **Publicar una capa desde su menú** (*Publish as Draft…* / *Publish Ready for Review…*),
  con el nombre de la rama como título propuesto y la descripción de sus commits, en
  cualquier capa sin PR: las de encima se quedan sin el.
- **Plantillas y md por capa.** En *Settings → Version Control → Upstack* hay una lista de
  plantillas de PR (nombre, título y descripción; `{branch}` y `{commits}`). Los diálogos de
  publicar y el de *Edit Title and Description…* dejan escribir el PR en sus campos o en
  `.upstack/<rama>.md` (en la raíz del repositorio; `# Título` en la primera línea y la
  descripción debajo), y elegir una plantilla o empezar vacío. Con el md, al aceptar se
  publica lo que diga el archivo en ese momento. El diálogo es modal: *Open in Editor* lo
  cierra y abre el archivo, y se vuelve a publicar. El plugin no toca `.gitignore`: añade
  `.upstack/` si no quieres versionar esos archivos.
- **Una rama en varias pilas** (capa de una y base de otra, o base de varias): se dice en
  cuántas está y se listan primero, marcadas *HEAD*. Cada una se abre desde su capa más alta
  que no sea base de otra pila, que es desde donde gh-stack la enseña.
- **Cerrar una pila desde la lista** (*Close Stack…* en el menú de su fila): gh-stack solo
  sabe qué pila cerrar desde una de sus ramas, y en la base de varias (dos pilas sobre
  `main`) no hay ninguna. Cambia antes a una capa que solo tiene esa pila (`git checkout`),
  espera a que se cargue y abre el diálogo de siempre de *Close Stack…*. Si se cancela, HEAD
  se queda en esa capa. Sin una capa local solo suya (todas son base de otra pila, o solo
  están en el remoto) sale desactivada y dice por qué. No se ofrece en las capas, ni con
  varias pilas elegidas, ni en las pilas sin ramas (esas se olvidan).
- **Fusionar la pila** (*Merge Stack…* o, desde una capa, *Merge Up to Here…*): GitHub
  fusiona ese PR y todos los de debajo de una vez, o ninguno. El diálogo enseña qué capas
  entran, su review y su CI, y el método (solo los que admite el repositorio; se recuerda el
  último). Con cola de merge, entran en la cola. Después, **Sync and Prune** borra las ramas
  fusionadas, desde el aviso o desde la banda que se queda hasta hacerlo.
- **La label de capa final** (*Settings | Version Control | Upstack*, grupo *Final-layer
  label*): nombre, color (selector o código hex) y descripción, por defecto `stack-final`,
  `8250DF` y "Top layer of a stack of pull requests". Cuando Upstack crea la label (*Create It
  and Retry*, o antes de fusionar) usa ese color y esa descripción, con `--force`: si ya existe,
  la actualiza.
- **Poner la label antes de fusionar** (opcional, **apagado por defecto**): con la casilla
  *Before Merge Stack, add the label to the last pull request being merged if it does not have
  it*, si el PR de arriba de lo que se fusiona no tiene la label, *Merge Stack…* y *Merge Up to
  Here…* primero la crean o actualizan, se la ponen a ese PR y se la quitan a las otras capas que
  la tengan (como *Mark as Final Layer*), y después fusionan. El diálogo enseña todos los
  comandos; si uno falla, no se fusiona nada.
- **Cerrar una pila entera** (*Close Stack…*): deshacerla en GitHub, cerrar sus PRs
  abiertos con un comentario opcional y borrar sus ramas remotas y locales. El diálogo lista
  cada PR y rama que toca y los comandos en el orden en que se ejecutan.
- **Listas guardadas en el disco** (*Settings | Version Control | Upstack*, *Lists kept on disk*): los últimos PRs e
  *issues* de cada repositorio, para verlos al abrir el proyecto. Se quedan en este equipo, 30 días como mucho.
  *Delete Them* los borra; en GitHub no cambia nada.
- **Comprobar el entorno** (*Settings | Version Control | Upstack*, botón *Check*): qué
  `gh` hay y dónde, con qué cuenta en cada host, qué versión de gh-stack, los remotos del
  repositorio y si GitHub admite pilas en él. Lo que falta trae su arreglo al lado:
  *Install*, *Upgrade gh-stack* o *Log In…*.
- **Iniciar sesión sin terminal** (*Log In…*): `gh auth login --web` pide un código de un
  solo uso, y un diálogo lo enseña, lo copia y abre la página de GitHub donde se escribe.
  Se ofrece también en la ventana, en una banda, cuando los datos de los PRs fallan por
  falta de sesión, y en el aviso de una escritura que falla por lo mismo.
- **Aviso si gh-stack no es la v0.3.0, la v0.2.1 ni la v0.1.1**, una vez por versión: el plugin lee su JSON y sus
  códigos de salida de esa versión. No bloquea nada.
- Pestaña **Log** con cada comando ejecutado y su salida.

**Menú “Stack” en la ventana Pull Requests** de IntelliJ (lista y detalle): listo / draft,
labels, `stack-final` y *Check Out Stack Locally* (`gh stack checkout <url>`).

| Operación | Comando |
|---|---|
| Nueva pila | `gh stack init [--base rama] capas…`: la base puede ser **cualquier rama**, local o solo remota, también una capa de otra pila. Las capas se autocompletan con las ramas del proyecto, como en *Añadir capa*; una que solo está en el remoto, antes `git branch --track rama origin/rama` |
| Añadir capa | `gh stack add rama` (con `gh stack top` antes si no estás arriba; commit opcional `-A`/`-u` `-m`; una rama que solo está en el remoto, antes `git branch --track rama origin/rama`) |
| Publicar decidiendo PR a PR | `gh stack submit --auto`, y después `gh pr edit <rama> --title … --body …` por cada PR nuevo y `gh pr ready` (o `--undo`) por cada cambio |
| Publicar como drafts | `gh stack submit --auto` |
| Publicar listos | `gh stack submit --auto --open` (antes muestra qué PRs cambian: `--open` también marca listos los drafts existentes) |
| Listo / draft | `gh pr ready <url>` / `gh pr ready <url> --undo` |
| Cambiar la base del PR | `gh pr edit <url> --base <capa de debajo>` |
| Ver los cambios de una capa | `git merge-base <capa de debajo> <capa>`, `git diff --name-status` y `--numstat` desde ahí, y `git cat-file blob <commit>:<archivo>` (solo leen: lo mismo que `git diff <capa de debajo>...<capa>`) |
| Qué cambió desde tu revisión | `gh api graphql --hostname <host> -f reviewed=<commit> …` (solo lee) |
| Labels | `gh pr edit <url> --add-label … --remove-label …` |
| Capa final | igual, con la label configurada (por defecto `stack-final`) |
| Sync / rebase | `gh stack sync` / `gh stack rebase` (`--continue`, `--abort`) |
| Rebase upstack | `gh stack rebase --upstack --no-trunk`, con checkout del IDE antes si no estás en esa capa y vuelta al terminar |
| Otros rebase | `gh stack rebase --downstack` y `gh stack rebase --no-trunk` |
| Push tras el rebase | `gh stack push` |
| Fusionar | `gh stack merge <pr> --yes --squash` (o `--merge`, `--rebase`; sin método con cola de merge), tras comprobar con `gh api repos/OWNER/REPO/stacks/<pr>` que no hay una pila con ese número |
| Label antes de fusionar (si está activado y el PR de arriba no la tiene) | `gh label create <label> --repo OWNER/REPO --color <hex> --description <texto> --force`, `gh pr edit <url> --add-label <label>` y `gh pr edit <url> --remove-label <label>` en las otras capas que la tengan, antes de `gh stack merge` |
| Tras fusionar | `gh stack sync --prune` |
| Cerrar una pila desde la lista | `git checkout <capa solo de esa pila>` y después lo de *Close Stack…*: `gh stack unstack`, `gh pr close <url>`, `git push origin --delete …`, `git switch <trunk>` y `git branch -D …` |
| Recuperar la rama de una capa | `git branch <rama> <último commit>` o `git branch --track <rama> origin/<rama>` |
| Borrar la capa de arriba sin PR | `git switch <capa de debajo>` si estás en ella, `gh stack unstack --local`, `gh stack init --base <trunk> <demás capas>`, `git branch -D <rama>` (y `git push origin --delete <rama>`) |
| Renombrar la rama de una capa sin PR | `gh stack unstack --local`, `gh api --method POST repos/OWNER/REPO/branches/<rama>/rename -f new_name=<nueva>` si está en GitHub, `git branch -m`, `gh stack init` con el nombre nuevo |
| Título de un PR | `gh pr edit <url> --title …` |
| Pestaña Pull Requests | `gh api graphql -f owner=OWNER -f name=REPO -f query=…pullRequests…` (solo lee) |
| Capas de la pila de un PR (**1/4**) | `gh api graphql --hostname <host> -f owner=OWNER -f name=REPO -F number=<pr> -f query=…stack…` (solo lee) |
| Checkout de una de esas capas | `git checkout <rama>`, o `gh pr checkout <url>` si la rama no está en local |
| Lista, página y nombres de los *issues* | `gh api graphql --hostname <host> …` (solo lee; se ve entero al pasar el ratón por *Refresh*) |
| Valores de los filtros de *issues*: labels, personas, milestones, tipos, estados, campos, proyectos y equipos | `gh api graphql --hostname <host> …` y `gh label list` (solo leen, la primera vez que se usa cada filtro) |
| Crear un *issue* | `gh issue create --repo OWNER/REPO --title … --body … [--label …] [--assignee …] [--milestone …] [--type …]` |
| Personas, labels, tipo y milestone de un *issue* | `gh issue edit <url> --add-label … --remove-label … --add-assignee … --milestone … --type …` (solo lo que cambia) |
| Empezar un *issue* | `gh stack add <rama>`, `gh stack init <rama>`, `git switch --no-track -c <rama> <base>` o `gh issue develop <url> --name <rama> [--base <base>] --checkout`; después, su estado y `gh issue edit <url> --add-assignee @me` |
| Lo que dicen de un *issue* los PRs que ya existen | `gh api graphql …` (lee sus descripciones) y `gh pr edit <url> --body …` en los que cambian |
| Enlazar y desenlazar un *issue* de un PR | `gh api graphql --hostname <host> -f id=<issue> -f pull=<pr> -f query=…` con `addCloseIssueReferences` o `removeCloseIssueReferences`; `gh pr edit <url> --body …` si lo dice la descripción |
| Novedades de tus *issues* | `gh api graphql --hostname <host> -f search='repo:OWNER/REPO is:issue involves:@me …' …` (solo lee, cada dos minutos) |
| Relaciones de un *issue* | `gh issue edit <url> --parent …`, `--remove-parent`, `--add-sub-issue …`, `--remove-sub-issue …`, `--add-blocked-by …`, `--add-blocking …` y sus `--remove-…`; `gh api graphql …` con `addRelatesTo`, `removeRelatesTo` o `reprioritizeSubIssue` (el orden) |
| Un sub-issue nuevo | `gh issue create … --parent <url>` |
| Una pila desde los sub-issues | `gh stack init <rama>… [--base <base>]` y `gh issue edit <url> --add-assignee @me` en cada uno |
| Varios *issues* a la vez | `gh issue edit <url> <url>… --add-label …` (y las demás opciones); el estado, los proyectos, cerrar y reabrir, uno por uno |
| Proyectos de un *issue* | `gh api graphql --hostname <host> …` con `addProjectV2ItemById`, `updateProjectV2ItemFieldValue`, `clearProjectV2ItemFieldValue` o `deleteProjectV2Item` |
| Labels del repositorio | `gh label create`, `gh label edit` y `gh label delete <nombre> --yes`, con `--repo OWNER/REPO` |
| Milestones del repositorio | `gh api --method POST\|PATCH\|DELETE repos/OWNER/REPO/milestones[/N] …` |
| Adjuntar archivos y artefactos de un *issue* | `gh issue edit <url> --attach …`, `gh issue comment <url> --attach …`, `gh issue artifact …` |
| Fijar, bloquear, pasar a otro repositorio y borrar un *issue* | `gh issue pin`, `unpin`, `lock`, `unlock`, `transfer <url> OWNER/REPO` y `delete <url> --yes` |
| Versiones de un texto y sugerencias de un agente | `gh api graphql --hostname <host> -f id=… -f query=…` (`userContentEdits` solo lee; `applyPendingIssueSuggestions` y `rejectPendingIssueSuggestions`) |
| Ordenar las casillas | `gh api graphql …` (lee el texto) y `gh issue edit <url> --body …` |
| Cerrar como duplicado | `gh issue close <url> --duplicate-of <url>` |
| Estado, campos y avisos de un *issue*; fijar un comentario; quitar un duplicado | `gh api graphql --hostname <host> -f id=<issue> … -f query=…` con `setIssueStatus`, `setIssueFieldValue`, `updateSubscription`, `pinIssueComment` o `unmarkIssueAsDuplicate` |
| Borrar u ocultar un comentario | `gh api graphql --hostname <host> -f id=<comentario> -f query=…` con `deleteIssueComment`, `deletePullRequestReviewComment`, `minimizeComment` o `unminimizeComment` |
| Comentar, editar, cerrar o reabrir un *issue* | `gh issue comment <url> --body …`, `gh issue edit <url> --title … [--body …]`, `gh issue close <url> --reason completed` (o `"not planned"`), `gh issue reopen <url>` |
| Comentarios de revisión de un PR | `gh api graphql --hostname <host> --paginate --slurp -f owner=OWNER -f name=REPO -F number=<pr> -f query=…reviewThreads…` (solo lee) |
| Resolver / reabrir una conversación | `gh api graphql --hostname <host> -f threadId=<hilo> -f query=…resolveReviewThread…` (o `unresolveReviewThread`) |
| Responder a una conversación | `gh api graphql --hostname <host> -f id=<hilo> -f body=… -f query=…addPullRequestReviewThreadReply…` |
| Enviar una revisión con sus comentarios | `gh api graphql --hostname <host> -f id=PR_ID -f path0=… -f text0=… -f query=…addPullRequestReview…` |
| Archivos de los cambios de un PR | `gh api graphql --hostname <host> -f owner=OWNER -f name=REPO -f e0=<commit>:<ruta> … -f query=…object(expression:)…` (solo lee) |
| Checks de un PR | `gh pr checks <pr> --repo OWNER/REPO --json name,state,bucket,link,workflow,description,startedAt,completedAt` (solo lee) |
| Pasos de un check | `gh run view <run> --repo OWNER/REPO --json jobs` (solo lee; GitHub Actions) |
| Log de un paso, copiar un fallo o un paso | `gh run view --job <job> --repo OWNER/REPO --log` (solo lee; GitHub Actions) |
| Relanzar un check | `gh run rerun <run> --failed --repo OWNER/REPO` (solo GitHub Actions) |
| Relanzar un solo job | `gh run rerun --job <job> --repo OWNER/REPO` |
| Parar una ejecución | `gh run cancel <run> --repo OWNER/REPO` |
| Publicar una capa | `gh stack submit --auto`, `gh pr edit <rama> --title … --body …` y, si es lista, `gh pr ready <rama>`. Con capas sin PR encima, antes `gh stack unstack --local` y `gh stack init --base <trunk> <capas hasta ella>`, y después otra vez con todas |
| Pregunta de rerere | `git config rerere.enabled true` y `git config rerere.autoupdate true`, o `git config gh-stack.rerere-declined true` |
| Comprobar el entorno | `gh --version`, `gh auth status --json hosts`, `gh stack --version` y `gh api repos/OWNER/REPO/stacks?per_page=1` (solo leen) |
| Iniciar sesión | `gh auth login --web --hostname <host>` |
| Actualizar gh-stack | `gh extension upgrade gh-stack` |

Cada diálogo muestra en vivo la línea `$ gh …` que va a ejecutar.

## Requisitos para usarlo

- [GitHub CLI](https://cli.github.com) con sesión iniciada (`gh auth login`, o *Log In…*
  desde el plugin).
- La extensión `gh-stack` (`gh extension install github/gh-stack`), en su v0.3.0, v0.2.1 o v0.1.1. Si falta,
  el plugin ofrece instalarla; si es otra versión, avisa.
- IntelliJ IDEA 2026.2 o posterior, con el plugin Git activo.

*Settings | Version Control | Upstack | Check* dice cuál de las tres primeras cosas falta.

## Decisiones

- **`stack-final` es única por pila.** Al marcar una capa como final desde Stacks se quita
  de las otras capas que la tuvieran. Si la label no existe en el repositorio, se ofrece
  crearla, con el color y la descripción de *Settings*.
- **Publicar listos pide confirmación** y enseña qué PRs cambian. La opción *Publish as
  Drafts* queda en el mismo diálogo. Para elegir PR a PR está *Publish Stack…*.
- **El menú de una capa solo tiene acciones de esa capa.** Las de toda la pila dicen
  *Stack* y están en la barra y en el clic derecho fuera de las filas. gh-stack no publica
  una capa suelta (`gh stack submit` sube todas las que no tienen PR): el *Publish* de una
  capa deja de seguir la pila en local, la vuelve a crear solo hasta ella para el `submit` y
  después entera, así que las de encima se quedan sin PR. Con capas fusionadas o en cola no
  se puede, y avisa de las de debajo que salen con ella.
- **Renombrar solo ramas sin PR.** GitHub cierra el PR cuya rama se renombra, y un PR no
  puede cambiar de rama. Con PR, la acción se ve desactivada y lo explica. El título es otra
  acción, *Edit Title and Description…*.
- **Menús de lista, no `JPopupMenu`**, para que cada opción enseñe su tooltip. El menú
  *Stack* de Pull Requests es del plugin GitHub: ahí la explicación y el comando solo salen
  en la barra de estado.
- **Iniciar sesión sin terminal.** La API de pestañas de la terminal del IDE es experimental
  en la 2026.2 y la anterior está deprecada: ninguna pasa el Plugin Verifier. No hace falta:
  sin terminal, `gh auth login --web` no pregunta nada, imprime el código de un solo uso y
  espera. Va sin `--git-protocol`, para no cambiar el protocolo de git del host. El token lo
  guarda gh; el plugin solo ve el código, que también queda en el Log.
- **La versión de gh-stack se avisa, no se exige.** Una vez por sesión se mira
  `gh stack --version`; si no es la v0.3.0, la v0.2.1 ni la v0.1.1, sale un aviso (uno por versión) con *Upgrade* si
  es anterior. Con una posterior todo sigue igual: el JSON se lee de forma tolerante.
- **Varios remotos**: si gh-stack no sabe cuál usar, se pregunta una vez y se recuerda por
  proyecto.
- **La base de una pila nueva es libre.** Se propone la rama actual (como
  `git checkout -b`), salvo cuando se adopta una rama suelta como primera capa. Si estás
  en una capa de otra pila, primero se hace checkout de su base, porque gh-stack no deja
  empezar una pila desde una capa.
- **Olvidar una pila sin ramas** sin tocar nada más. gh-stack 0.1.1 solo deja de seguir
  una pila desde una de sus ramas o por su número en GitHub, que una pila de un solo PR no
  tiene. El plugin recrea una de sus ramas **en el commit actual**, cambia a ella (mismo
  commit: no cambia ningún fichero ni se pierden cambios locales), ejecuta
  `gh stack unstack --local`, vuelve y la borra. Si algo falla a medias, deshace solo lo que
  hizo. Todo aparece en el Log y en la vista previa del diálogo.
- **Cerrar una pila va en un orden fijo**: `gh stack unstack` primero, con las ramas aún
  vivas (si no, gh-stack se queda con una pila sin ramas); después `gh pr close` de la cima
  hacia abajo, `git push --delete` y `git branch -D`. Si GitHub no deshace la pila (PRs en
  cola o con auto-merge), gh-stack sale bien pero la sigue registrando: entonces no se
  cierra ni se borra nada. Las ramas remotas solo se borran si se cierran antes los PRs
  abiertos, y nunca una rama que es la base de otra pila. Antes del diálogo se pregunta al
  remoto qué ramas tiene (`git ls-remote`), porque lo que git sabe en local puede estar
  atrasado.
- **Borrar la capa de arriba sin `modify`.** gh-stack 0.1.1 solo saca capas con
  `gh stack modify`, que es interactivo. Para la de arriba sin PR, el plugin deja de seguir la
  pila en local y la vuelve a crear con las demás capas, que gh-stack adopta tal cual. Sus PRs
  se encuentran al leer la pila, y el siguiente `submit` o `sync` adopta la pila de GitHub
  porque tiene los mismos PRs. No se ofrece con capas fusionadas o en cola: la pila de GitHub
  las guarda y la nueva no las tendría. Si `init` falla, se vuelve a crear la pila como estaba.
  Antes de dejar de seguirla se pasa por las ramas a las que irá `init`: si git no puede cambiar a
  una por cambios sin commit, se para ahí, con la pila intacta. Igual al renombrar y al publicar
  una sola capa.
- **Una capa sin rama no se puede sacar con `modify`**: gh-stack se niega a abrir la pila
  (*failed to check linearity*). Por eso *Remove From Stack…* recupera antes la rama.
- **Checkout** con el de Git4Idea (smart checkout y diálogo de cambios locales), no con
  `gh stack checkout`, salvo al traer una pila que solo existe en GitHub.
