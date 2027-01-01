# Changelog

Cada versión, con lo que trae. La regla de versiones está en
[docs/roadmap.md](docs/roadmap.md#versiones).

## 0.30.0 — Pedir menos a GitHub, y todo con el mismo nombre

- **Volver a abrir un PR o un *issue* no lo lee otra vez**: si se leyó hace un momento no pregunta nada, y si no, hace una sola pregunta
  corta y lee lo demás solo si algo cambió.
- **La página aparece por partes**, según va llegando cada una, en vez de esperar a la más lenta.
- ***Changes* aprovecha lo que ya leyó la página**: las conversaciones, y los archivos mientras los commits sean los mismos.
- ***Refresh* conserva las páginas** que trajo *Load more*.
- **Labels, personas y milestones** se leen una vez y se olvidan en cuanto cambias alguno desde aquí.
- **Borrar las listas guardadas en el disco**, en *Settings → Version Control → Upstack*, con lo que ocupan.
- **Cada acción se llama igual en todas partes**: *Open on GitHub*, *Mark ready for review*. Los checks tienen los mismos iconos en todas
  las vistas, y los datos de un PR, el mismo orden en la pila y en la lista. *Open on GitHub* está también en la página.
- **Si no hay repositorio, remoto o PRs que enseñar**, se dice en el centro de la lista. Con un solo repositorio no sale su selector.
- ***Show Layer Changes* ya no frena el IDE** al arrancar git, y los ajustes avisan mientras escribes si el refresco es demasiado
  frecuente.
- **Por dentro**: la interfaz está repartida en paquetes, las dos listas y los dos diálogos de fusionar comparten su código, y el servicio
  de pilas se divide en escrituras, rebase y entorno.

## 0.29.0 — Revisar solo lo nuevo

- **Lo que cambió desde tu revisión**: si revisaste un PR y después llegaron cambios, *Changes* dice en cuántos archivos y *See Only
  That* los enseña contra la versión que revisaste. Funciona también si la rama se rebasó.
- **Show Layer Changes se abre en la misma vista que los cambios de un PR**, con su lista de archivos, su filtro y *Open in editor*.
  Se lee con git, así que sirve para una capa que aún no has publicado, y se actualiza sola con cada commit.

## 0.28.0 — Todo lo demás de los *issues*

- **Varios a la vez**: selecciónalos con ⇧ o ⌘ (Ctrl) y cambia su estado, personas, labels, tipo, milestone o proyectos, o ciérralos.
  Si GitHub rechaza alguno, los demás cambian y ese se queda seleccionado, con el motivo.
- **Los formularios de tu repositorio** se rellenan en el IDE. Lo obligatorio se avisa antes, y el texto queda como lo escribe GitHub.
- **Proyectos**: en cuáles está un *issue* y en qué columna. Se añade, se mueve y se saca. Si tu sesión de `gh` no tiene permiso para
  proyectos, dice el comando que lo arregla.
- **Labels y milestones del repositorio**: crear, cambiar y borrar, con cuántos *issues* los usan.
- **More… en la página de un *issue***: adjuntar imágenes y vídeos, sus documentos y enlaces, qué decía antes cada texto (y volver a
  ponerlo), duplicar, fijar, bloquear la conversación, pasarlo a otro repositorio y borrarlo, que pide escribir su número.
- **Un *issue* nuevo desde un comentario**, que lo cita y lo enlaza.
- **Lo que propone un agente** se ve arriba, con su motivo, y se acepta o se descarta.
- ***Go to Issue…***, con doble Shift, abre uno por su número o sus palabras.

## 0.27.0 — Las relaciones entre *issues*

- **Padre, sub-issues, bloqueos y relacionados** se ponen y se quitan al lado de la página de un *issue*, también con *issues* de
  otros repositorios. Lo que GitHub no aceptaría (que uno sea parte de sí mismo, que dos se esperen entre sí) se dice antes de
  pedirlo; y si un *issue* ya es parte de otro, se pregunta antes de moverlo.
- **Sub-issues**: crear uno nuevo desde su padre, añadir uno que existe, cambiar su orden y sacarlo.
- **Una pila desde los sub-issues**: una capa para cada uno, en el orden que elijas, y cada capa cierra el suyo.
- **Ordenar las casillas de una descripción**: añadir, subir, bajar y borrar, con lo que tienen debajo. Una casilla se convierte en un
  *issue* o en un sub-issue, y desde entonces dice su número.

## 0.26.0 — De un *issue* a su pila, y vuelta

- **Start Work…** crea la rama de un *issue*: una capa sobre tu pila, una pila nueva o una rama suelta, con su nombre ya propuesto.
  Si quieres, el *issue* pasa a *In progress* y queda a tu nombre. *New Stack* y *Add Layer* también pueden ser para un *issue*.
- **La pestaña *Work* de un *issue***: sus ramas y sus PRs, los de una pila juntos, y cuál de ellos lo cierra. Desde ahí vas a la
  rama, a su capa o publicas.
- **Publish dice qué cierra cada *issue***: la pila entera, una capa o ninguna. Se escribe en las descripciones, también en las de los
  PRs que ya estaban. Con la pila entera lo cierra la última capa; si luego pones otra encima, *Publish* lo pasa a ella.
- **Fusionar avisa de qué *issues* se cierran y cuáles siguen abiertos**. Si GitHub deja abierto uno que debía cerrarse, sale un
  aviso con *Close*.
- **Cerrar una pila** dice qué *issues* se quedan sin trabajo y puede devolverlos a por hacer o quitarte de ellos.
- **Cada capa y cada PR enseñan los *issues* que cierran**; un clic los abre. Y desde la página de un PR se enlazan y se desenlazan.
- **Te avisa de lo que pasa en tus *issues***: respuestas, menciones, asignaciones, cierres y cuando uno deja de estar bloqueado. Solo
  mientras usas el IDE; se apaga en *Settings*.
- Las plantillas de PR aceptan `{issue}`, `{issue_title}` y `{closes}`.

## 0.25.0 — Escribir y organizar *issues*

- **Crear un *issue* sin salir del IDE**: *New Issue…* en la pestaña, o desde *Find Action*. Con las plantillas de tu repositorio, y
  con personas, labels, tipo y milestone. La ventana no bloquea el código, guarda lo escrito si la cierras y no se va hasta que
  GitHub lo tiene. *Create more* deja otra lista para el siguiente.
- **Todo lo de al lado de su página se cambia ahí mismo**: estado, personas (también los agentes que admita el repositorio),
  labels, tipo, milestone, los campos de tu organización y los avisos que te llegan. Se ve al momento y, si GitHub lo rechaza,
  vuelve a como estaba y dice por qué.
- **Cerrar como duplicado**, eligiendo de cuál por sus palabras, su número o su dirección; y deshacerlo.
- **Comentarios**: borrarlos, ocultarlos con su motivo, volver a enseñarlos y fijar uno arriba del *issue*. Los ocultos salen plegados,
  también en los PRs.
- **Nadie pisa lo de nadie**: si otra persona cambió el texto mientras lo editabas, se avisa antes de guardar y se pueden
  comparar los dos.
- **Las reacciones se ven al pulsarlas.**

## 0.24.0 — Encontrar cualquier *issue*

- **La búsqueda se completa sola**, con todos los filtros que GitHub tiene para los *issues* y los valores de tu repositorio:
  labels con su color, personas, milestones, tipos, estados, proyectos, equipos, campos de la organización, fechas y otros
  *issues*. Flecha abajo los enseña todos, Tab pone uno.
- **Los filtros más usados, a un clic**: autor, asignado, label, tipo, estado, milestone y orden. *More* tiene el resto:
  lo que tiene o le falta, bloqueados, motivo de cierre, fechas, comentarios, reacciones… Lo que eliges se escribe en la búsqueda,
  y lo que escribes se ve en los filtros: es lo mismo.
- **Tus propias vistas**: guarda con un nombre la búsqueda que usas cada día. Se queda en el proyecto, para ese repositorio.
  *Copy as GitHub Search* la copia para pegarla donde quieras.
- **Por grupos**: estado, tipo, persona, milestone, *issue* padre o un campo de tu organización.
- **Un filtro mal escrito se dice**, en vez de enseñar una lista vacía, con un clic para buscarlo como texto.
- **Al escribir, lo que coincide sigue a la vista** mientras GitHub contesta.
- Corregido: una búsqueda con `OR` traía *issues* de otros repositorios.

## 0.23.0 — Los *issues*, aquí dentro

- **Una pestaña nueva, *Issues***, al lado de *Pull Requests*: los abiertos y los cerrados con cuántos hay, vistas como
  *Assigned to me*, *Without a pull request* o *Recently updated*, y una búsqueda que hace GitHub en todos, no solo en los
  que se ven. Escribe `#12` y pulsa Intro para ir a ese, sea un *issue* o un PR.
- **Cada *issue* se abre en su pestaña del editor**, como los PRs: descripción, comentarios, qué PR lo cierra, a cuál
  pertenece, sus sub-issues y qué lo bloquea. En *Activity* está todo lo que pasó. Se comenta, se edita, se cierra y se
  reabre ahí mismo.
- **Las casillas se marcan donde se leen**, en *issues* y en PRs. Solo cambia esa casilla: lo que otra persona haya escrito
  mientras tanto se queda, y si esa casilla ya no está, lo dice.
- **Los números llevan a su página sin salir del IDE**: `#12`, `GH-12`, `owner/repo#12` y las direcciones de GitHub. Al pasar
  el ratón se ve su título y su estado; con el botón derecho, abrirlo en GitHub o copiar el enlace.
- **Comentar, responder y resolver ya no hay que repetirlo** si hay algo en marcha: esperan su turno y salen solos.
  Cerrar, fusionar y hacer rebase se siguen parando con un aviso.

## 0.22.0 — Siempre se ve el siguiente paso

- **El botón grande de un PR es lo que toca hacer**: marcarlo como listo, ver el check que falla, ver las
  conversaciones, pedir o enviar una revisión, actualizar la rama, pasar a ella o fusionar.
- **Todo lo apagado dice por qué lo está**, en los menús y en los botones.
- **Desde una capa de la pila se abre la página de su PR**, con sus checks, sus cambios y sus conversaciones. Ya no hay
  ventanas sueltas. En el menú: *Open Pull Request*, *Show Checks*, *Show Pull Request Changes* y *Show Review Threads*.
- **Enviar una revisión no tapa el código.** *Submit Review…* se queda abierta mientras lees y comentas, y se lleva lo que
  añadas. Si la cierras, lo escrito sigue ahí mientras el proyecto esté abierto.
- **Waiting for my review**: un filtro con los PRs que esperan tu revisión. El estado, el orden y el filtro de revisión se
  recuerdan en cada proyecto.
- Si la lista falla o los filtros no dejan nada, ahí mismo está cómo arreglarlo: *Try again*, *Clear the filters* o
  *Log In…*. La página también ofrece iniciar sesión.
- Tras enviar una revisión, o si fusionan el PR con su página abierta, un aviso ofrece lo siguiente.
- Un solo *Refresh* para toda la página, abajo, y las flechas de archivo junto a su nombre.
- **Con el teclado**: lo que se pulsa responde a Intro y Espacio y se ve dónde está el foco. En la pila, las flechas
  derecha e izquierda despliegan y pliegan una capa.

## 0.21.0 — La misma pieza en todas partes

Sobre todo por dentro: lo que estaba escrito dos o tres veces queda en un solo sitio, como base de lo que viene.

- **Personas, equipos, milestone y labels se eligen igual.** Buscar, subir y bajar con las flechas y marcar con Intro o
  Espacio, sin soltar el teclado. Siempre se ve qué se añade y qué se quita antes de aplicar.
- **Resolver dice lo mismo en todas partes**: *Resolve* y *Unresolve*, y mientras tanto *Resolving…*.
- **Un cambio en un PR se ve donde esté abierto**: la lista y su página se enteran a la vez, lo hagas desde donde lo hagas.
- Fusionar, editar labels y leer la pila de un PR ya no se quedan esperando si GitHub no contesta: se cortan al minuto
  y lo dicen, y comparten el límite de lecturas a la vez.

## 0.20.0 — Revisar sin salir del código

- **Responder y resolver bajo la línea.** Un clic en una conversación de *Changes* la abre ahí mismo, entera. En
  *Threads* también se responde, en la misma tarjeta que en *Overview*.
- **Comentarios que esperan a tu revisión.** *Comment…* ofrece *Add to Review*: se queda bajo su línea, solo lo ves tú, y
  *Submit Review…* los manda todos juntos. Si hay commits nuevos busca sus líneas; si ya no están, lo dice y no
  envía la revisión hasta que lo descartes.
- **Comentar desde el margen.** Al pasar el ratón sale un **+** en las líneas en las que GitHub admite comentarios. Con
  varias seleccionadas, comenta en todas. *Suggest a change* pone esas líneas en el comentario, para cambiarlas.
- **Next conversation** va a la siguiente sin resolver, también en los demás archivos.
- **La descripción y los comentarios se editan en su tarjeta**, sin diálogo. Si GitHub tiene otro texto, lo dice.
- **Los archivos de los cambios se leen juntos**, hasta diez por petición, y no de uno en uno. El que abres va primero.
- **La pila de un PR (1/4) se ve al momento** si ya se había leído, y se pone al día por debajo.
- **Intro abre el PR** elegido en la lista. En las cajas de texto, Tab pasa al botón siguiente y Escape sale; si habías
  escrito algo, pregunta antes.
- Corregido:
  - Marcar dos archivos seguidos como vistos podía deshacer el segundo.
  - Resolver en *Threads* tardaba en verse en las otras pestañas.
  - Un push con las mismas líneas y archivos dejaba *Changes* en el commit anterior.
  - Un PR cambiado con la lista oculta seguía igual al volver a ella.
  - La fila elegida se salía de su lista y tapaba lo de al lado.
  - Los filtros de *Threads* no marcaban cuál estaba puesto.
  - El número de un PR salía con coma de miles en algunos avisos.
  - Un título o una rama que empiezan por `<html>` salen tal cual.
- Comentar, resolver o marcar ya no guarda los archivos abiertos ni vuelve a leer el repositorio entero.

## 0.19.1 — La lista de PRs, al abrir el proyecto

- **Pull Requests enseña la última lista en cuanto se abre el proyecto**, mientras lee GitHub. Lo dice
  abajo hasta que llega la nueva. Se guarda en la carpeta de sistema de la IDE, en tu equipo.
- **Las labels, personas y milestones para elegir** se leen una vez cada dos minutos, y no en cada diálogo.

## 0.19.0 — Menos esperas y menos peticiones

- **La página de un PR abierta pregunta mucho menos.** Cada 30 segundos hace una sola pregunta corta; si
  nada cambió, no vuelve a leer lo demás. Cada cinco minutos lo lee entero de todos modos, por lo que esa
  pregunta no ve (reacciones y comentarios reescritos).
- **Nada se refresca solo si no lo miras**: ni con la pestaña oculta ni con la IDE sin el foco. Al volver,
  se pone al día. Si la página de un PR no se puede leer, espera el doble cada vez, hasta cinco minutos.
- **Como mucho cuatro lecturas a la vez** de las pantallas de PRs, y dos que piden lo mismo comparten una.
  La que no contesta en 60 segundos se corta y lo dice.
- **La lista de *Pull Requests* se queda como estaba** al ir a otra pestaña y volver: con lo que trajo
  *Load more* y lo que tenías seleccionado.
- **La pila y los datos de sus PRs se leen a la vez**, y al volver a un repositorio se ve la pila que
  tenía mientras se lee de nuevo.
- **El log de un job terminado se lee una sola vez**: no cambia.
- **Las fotos de perfil se descargan una vez** para toda la IDE, y se guardan en disco una semana.

## 0.18.0 — La página de un PR, con sus cambios, checks y conversaciones

- **Pestañas dentro de la página de un PR**, como en GitHub: *Overview*, *Changes*, *Checks* y
  *Threads*, cada una con su número (en *Checks*, los que fallan). Antes eran tres ventanas aparte.
  Lo que la página ya leyó no se vuelve a pedir al abrirlas. Desde una tarjeta de *Pull Requests*,
  el chip de checks, el icono de comentarios y el menú abren la página en su pestaña; desde una
  capa de la pila siguen siendo ventanas.
- **Changes, rehecha.** Arriba, los archivos con su estado, sus líneas y un filtro, que se pueden
  plegar; debajo, el diff, a una o dos columnas y con el archivo entero o solo lo que cambia.
  - *Viewed* marca el archivo en GitHub y pasa al siguiente sin ver. Son las mismas marcas que en el
    navegador; si el archivo cambió después, sale con un punto.
  - *Comment…* comenta en la línea del cursor o en las seleccionadas.
  - Un clic en una conversación bajo su línea la abre en *Threads*, para resolverla o copiarla.
  - *Open in editor*, si la rama del PR es la que tienes puesta.
- **Los cambios se leen antes**: lo que no depende de otra lectura se pide a la vez, y un archivo ya
  visto no se vuelve a pedir.
- **Ramas creadas o borradas en la terminal.** La pila se leía con lo que la IDE recordaba de git, que
  podía ir por detrás: una capa sin su rama no lo decía, y borrar una capa recién hecha dejaba su
  rama. Ahora se mira git antes.

## 0.17.1 — La IDE ya no se frena con la página de un PR abierta

- **La IDE iba muy lenta con la pestaña de un PR abierta**, también sin tocarla. Al pintar cada texto
  se pedía recolocar la página entera, que se volvía a medir y a pintar, sin fin. Con un PR grande, la
  interfaz estaba ocupada el 88 % del tiempo; ahora, nada. Además, cada avatar se recortaba y escalaba
  en cada pintada, y cada párrafo medía la ventana completa de la IDE.
- **Cerrar la pestaña de un PR y volver a abrirla** enseña al momento lo que tenía, y lee GitHub por
  detrás. Antes empezaba de cero.

## 0.17.0 — Repetir un job, parar una ejecución, y pilas que no se sueltan

- **Checks: repetir un solo job y parar la ejecución.** *Re-run this job* (`gh run rerun --job`) en
  cualquiera que haya terminado, y *Stop the run* (`gh run cancel`), que antes pregunta. Mientras
  quede algo en marcha, las opciones de repetir salen apagadas y dicen por qué: GitHub no lo admite.
- **Renombrar o borrar una capa, y publicar solo una, ya no pueden dejar la pila sin seguir.** Con
  cambios sin commit que git no puede llevarse, se paraba a medias. Ahora se comprueba antes de
  tocar nada.
- **Publicar avisa si GitHub dejó la pila como estaba.** `gh stack submit` puede decirlo y terminar
  bien; antes salía *Stack published*.
- **gh-stack 0.3.0** es una versión conocida, y con un `gh` reciente se vuelve a ofrecer instalar la
  extensión cuando falta.
- Leer el estado de git ya no bloquea el índice mientras haces otra cosa en la terminal.

## 0.16.3 — Merge desde la página de un PR, y aprobaciones de code owners

- **Merge desde la página de un PR.** Botón *Merge pull request*, con la misma ventana de
  confirmación que el menú de la lista; apagado mientras algo lo bloquee, y dice qué. Sustituye a
  *View Merge Status*. El resumen se ve como en GitHub: recuadros unidos, un escudo en quien tiene
  que aprobar y, aparte, los revisores que solo comentaron.
- **Aprobación de un *code owner*.** Si la regla de la rama la exige sin pedir un número de
  aprobaciones, *Approvals* decía *None required*; ahora dice que falta una.

## 0.16.2 — La página de un PR en su pestaña, y merge desde la lista

- **Menú de una tarjeta, reorganizado.** Clic derecho en *Pull Requests* suma *Open Pull Request*,
  *Merge…* (con auto-merge; en una pila, `gh stack merge` con los de debajo), *Submit Review…*,
  *Check Out Stack*, *Reviewers…*, *Assignees…* y *Close Pull Request…*. Editar y copiar pasan a
  submenús, y *Checks…* enseña el estado en su icono.
- **Una pestaña del editor por PR.** Doble clic en una tarjeta abre la página del pull request en
  una pestaña del editor, con su número (`#12`) como título, en vez de dentro de la ventana
  Stacks. Abrir otra vez el mismo PR enfoca su pestaña en lugar de duplicarla, y al cerrarla se
  detiene su refresco cada 30 segundos.

## 0.16.1 — Compatible otra vez con la 2026.2

- **IntelliJ IDEA 2026.2.** La 0.16.0 fallaba ahí con `NoSuchMethodError` al ejecutar cualquier
  operación de la pila, al refrescar los pull requests o al cerrar algunos diálogos.
- Sin las API obsoletas de la plataforma que avisaba el Marketplace: buscar `gh` en el PATH, abrir
  el md de un PR en el editor y leer el Markdown de los comentarios.

## 0.16.0 — Todos los PRs del repositorio, y su pila

- **Pestaña Pull Requests.** Los PRs del repositorio en tarjetas: estado, autor, rama, review,
  checks, conflictos, tamaño, labels y conversaciones de revisión. Con búsqueda, filtros (estado,
  autor, label, asignado y review), orden por fecha y *Load more*; se refresca sola mientras está
  en pantalla. Cuántos PRs lee cada vez se elige en Settings.
- **Recorrer la pila como en GitHub.** Un PR apilado enseña su posición (*1/4*). Al pulsarla sale
  la pila entera, de la capa de arriba a la rama base, leída de GitHub: no hace falta tenerla en
  local. Elegir una capa hace checkout de su rama (`git checkout`, o `gh pr checkout` si aún no está en
  local), aunque la lista no la tenga cargada o la oculte un filtro. En un GitHub Enterprise sin
  pilas la lista funciona igual, sin la posición.
- **Una pestaña por PR.** Doble clic en una tarjeta: el PR como en su página de GitHub, con lo que
  falta para el merge, los checks, la descripción, los comentarios y las conversaciones. Se comenta,
  responde, resuelve, revisa o cierra desde ahí, y se actualiza sola cada 30 segundos.
  La columna lateral se pliega con *Details*.
- **Copy Review Comments…** Las conversaciones de revisión una por una, por archivo, con su código
  y como las muestra GitHub. Se resuelven o se reabren, y se copian (una, las de un archivo o las
  marcadas) en Markdown para pegarlas en un asistente.
- **Checks paso a paso.** La ventana de checks lista los pasos de cada job de GitHub Actions y abre
  el log de cada uno, con los errores del que falló arriba. *Copy failure* los copia con su contexto.

## 0.15.12 — Plantillas de PR y un md por capa

- **Plantillas.** *Settings → Version Control → Upstack → Pull request templates*: una lista de
  plantillas (nombre, título y descripción) que se pueden añadir, editar y quitar. `{branch}` se
  sustituye por la rama de la capa y `{commits}` por lo que se propone de sus commits.
- **Dónde se escribe el PR.** Los diálogos *Publish as Draft…*, *Publish Ready for Review…* y,
  por cada capa nueva, *Publish Stack…* dejan elegir entre **escribirlo ahí** o **en un md de la
  capa**: `.upstack/<rama>.md` en la raíz del repositorio (la primera línea `# Título` es el
  título; el resto, la descripción). Con el md, lo que diga el archivo al aceptar el diálogo es
  lo que va a GitHub con `gh pr edit --title … --body …`. *Open in Editor* cierra el diálogo
  (es modal) y abre el archivo; se vuelve a publicar cuando esté listo. Al cambiar al md sin
  que exista, se crea con lo que había en los campos. Se recuerda la última elección.
- **Aplicar una plantilla o empezar vacío.** *Template:* ofrece *Empty* y las plantillas;
  *Apply Template* rellena los campos o, editando en el md, reescribe el archivo (pregunta antes
  de pisar otro texto).
- **Editar título y descripción de un PR.** *Edit Title…* pasa a *Edit Title and Description…*:
  lee la descripción (`gh pr view --json body`) y, si cambia, la manda con el título
  (`gh pr edit --title … --body …`); si no cambia, solo el título, como antes. Mismo editor
  (campos o md, plantilla o vacío).

## 0.15.11 — La ventana se refresca sola, cada el tiempo que elijas

- Mientras la pestaña *Stack* de la ventana *Stacks* está en pantalla, la pila se vuelve a leer
  sola cada 60 segundos (`gh stack view --json` y el estado de los PRs con `gh api graphql`):
  así llegan las revisiones, los checks que terminan y lo hecho fuera del IDE sin pulsar
  *Refresh*. Nunca mientras corre un comando, y cuenta desde la última lectura.
- El intervalo se elige en *Settings → Version Control → Upstack → Refresh the stack every*:
  0 lo apaga; si no, como mínimo 10 segundos.

## 0.15.10 — Add Layer ya no salta a lo alto de la pantalla

- Al escribir en *Add Layer…* una rama que ya existe, el aviso que aparece hacía que el diálogo
  parpadeara y saltara a lo alto de la pantalla: antes de repartir el ancho, el texto se medía
  con ancho negativo y pedía miles de píxeles de alto. Ahora pide una línea y el diálogo crece
  hacia abajo, sin moverse.

## 0.15.9 — La label de capa final, a tu gusto, y antes de Merge Stack si quieres

- **La label en Settings.** *Settings | Version Control | Upstack* tiene un grupo *Final-layer
  label* con su nombre, su color (selector de color o código hex) y su descripción; por defecto,
  los de siempre (`stack-final`, `8250DF`, "Top layer of a stack of pull requests"). Cada campo
  dice para qué sirve y con qué comando se usa. *Create It and Retry* (cuando el repositorio no
  tiene la label) la crea con ese color y esa descripción:
  `gh label create NOMBRE --repo DUEÑO/REPO --color RRGGBB --description TEXTO --force`.
- **Ponerla antes de Merge Stack (opcional, apagado por defecto).** Con la casilla *Before Merge
  Stack, add the label to the last pull request being merged if it does not have it*, si el PR de
  arriba de lo que se fusiona no tiene la label, *Merge Stack…* y *Merge Up to Here…* primero la
  crean (o la actualizan) con `gh label create … --force`, se la ponen a ese PR
  (`gh pr edit <PR> --add-label NOMBRE`), se la quitan a cualquier otra capa de la pila que la
  tenga, como *Mark as Final Layer*, y después fusionan. El diálogo de merge enseña todos esos
  comandos. Si uno falla, no se fusiona nada y el aviso dice por qué.

## 0.15.8 — La ayuda de Close Stack… en la lista de pilas

- La ayuda de *Close Stack…* en una fila de la lista de pilas mostraba la de la casilla
  *local* del diálogo de cierre (las dos usaban el mismo texto). Ahora explica que primero cambia
  a una capa que solo tiene esa pila y después abre el diálogo de siempre.
- Tras *Push Stack*, una lectura de la pila que llegue justo a la vez ya no puede volver a
  marcar las capas como pendientes de subir.

## 0.15.7 — Los checks de un PR: por qué fallaron, relanzarlos, abrirlos en GitHub

- **Ventana de checks.** Pulsar la pastilla *Checks* de una capa (o clic derecho sobre la capa
  → *Checks…*) abre una ventana con todos los checks de su PR y su estado (✗ falló, ● en
  marcha, ✓ pasó), quién los lanza (GitHub Actions u otra app) y un resumen arriba. Se leen al
  abrirla (`gh pr checks <n> --json …`), no en cada refresco; *Refresh* los vuelve a leer.
- **En cada check que falla**: *Why it failed* enseña dentro de la ventana las últimas líneas
  del log de los pasos que fallaron (`gh run view <run> --log-failed`), sin horas ni colores y
  solo las del job de ese check; *Re-run* vuelve a lanzar los jobs que fallaron de esa
  ejecución (`gh run rerun <run> --failed`) y relee la ventana y la pila; *Open on GitHub*
  abre la página del check.
- **Solo los checks de GitHub Actions se pueden relanzar desde aquí.** Los de otras apps
  (Vercel, CircleCI…) solo los relanza la app que los creó: la ventana no ofrece *Re-run* y lo
  dice («Only Vercel can re-run it»); *Why it failed* enseña lo que esa app publica, y el
  detalle completo está en su página. Si GitHub rechaza el relanzamiento (sin permiso de
  escritura en el repositorio), la ventana enseña el error de gh.
- Una ventana por PR, que no bloquea el IDE; la línea de abajo enseña el último comando.

## 0.15.6 — Bandas al día, nunca dos que se contradicen

- **Tras un rebase, la banda de *Push Stack* llega a la vez que se va la de *needs rebase*.**
  Antes salía en cuanto terminaba el rebase, junto a la de rebasar de la lectura anterior,
  que tardaba un momento en irse. Ahora las dos cambian con la misma lectura de la pila
  rebasada. El aviso con *Push Stack* sigue saliendo al terminar, como siempre.
- **La banda del rebase parado se va en cuanto *Continue* o *Abort* terminan.** Antes se
  quedaba hasta la siguiente lectura y, entretanto, se volvía amarilla («no se sabe cuántos
  conflictos quedan»). Y cuando un rebase se para, la banda de rebasar de antes se aparta
  hasta que sale la del rebase parado.
- **Los cambios de git a mitad de una operación ya no relean la pila**: se lee al terminar.
  Antes, un rebase o un push podían enseñar bandas de un paso intermedio.


- **Dos pilas sobre la misma base se pueden cerrar una a una.** En una rama que es la base de
  las dos (las dos sobre `main`), gh-stack no sabe cuál enseñar ni cuál cerrar, y nada
  quitaba ninguna. Ahora cada pila con ramas de la lista tiene *Close Stack…* en su menú de
  clic derecho: cambia a una capa que solo tiene esa pila (`git checkout`), espera a que se
  cargue y abre el diálogo de siempre de *Close Stack…* para esa pila sola. Si cancelas el
  diálogo, te quedas en esa capa. Si la pila no tiene ninguna capa local solo suya (sus ramas
  solo están en el remoto, o cada una es base de otra pila), la opción sale desactivada y dice
  por qué.

## 0.15.4 — Olvidar varias pilas a la vez

- **En la lista de pilas se pueden elegir varias a la vez** (Mayúsculas o Cmd/Ctrl + clic). Con
  todas las elegidas sin ramas (*Branches deleted*), el clic derecho ofrece *Forget N Stacks*:
  una confirmación con la lista y una sola operación que las olvida una tras otra
  (`gh stack unstack --local` desde una rama temporal de cada una, como al olvidar una sola).
  Si alguna de las elegidas aún tiene ramas, no se ofrece. *Recreate on Another Base…* sigue
  siendo de una sola pila, y el doble clic y Enter siguen actuando sobre una fila.

## 0.15.3 — Create Stack autocompleta las capas

- **El campo de capas de *Create Stack…* sugiere las ramas del proyecto** mientras escribes,
  como *Add Layer…*: locales y remotas, buscadas por cualquier palabra del nombre, y cada una
  dice a la derecha qué es. Se sugiere la palabra que estás escribiendo, así que sirve para
  cada capa de la lista. Las capas de otra pila activa salen al final y en gris.
- **Una rama que solo está en el remoto se adopta**: antes de `gh stack init` se crea la local
  que la sigue (`git branch --track`), y si el init falla se borra. Antes, init creaba otra
  rama con ese nombre desde la base.

## 0.15.2 — Merge Stack siempre a la vista

- *Merge Stack…* y *Close Stack…* pasan al principio de la barra, justo tras *Refresh*. Antes
  iban al final y, con la ventana estrecha, quedaban escondidos en el desborde (›).

## 0.15.1 — Los avisos de Add Layer ya no ensanchan el diálogo

- Los avisos de *Add Layer…* (que se cambia antes a la capa de arriba, que la rama ya existe o
  solo está en el remoto, que la capa de arriba no tiene commits) se parten en líneas al ancho
  del diálogo. Antes cada uno iba en una sola línea y, con nombres de rama largos, el diálogo
  se hacía tan ancho como el aviso.

## 0.15.0 — gh-stack 0.2.1 y enlace al repositorio

- Compatibilidad con gh-stack 0.2.1: lectura del catálogo compartido entre worktrees y aviso
  cuando un rebase se detiene en otro worktree. Se conserva el soporte para 0.1.1.
- La ficha del plugin incluye el enlace al repositorio público.

## 0.14.0 — Publicar cualquier capa

- **Publicar cualquier capa sin PR desde su menú**, no solo la de arriba: *Publish as Draft…*
  y *Publish Ready for Review…* ya no salen desactivadas si hay capas sin PR encima. Como
  `gh stack submit` publica todas, la pila se sigue en local solo hasta esa capa durante el
  `submit` y después otra vez entera; las de encima se quedan sin PR. Si se corta a medias, la
  pila se vuelve a crear como estaba. Con capas fusionadas o en cola sigue sin poderse.
- **Add Layer sugiere todas las ramas del proyecto**, locales y remotas, y sin pedirlas: al
  abrirse el diálogo y al escribir, aunque el IDE tenga desactivado *Show suggestions as you
  type*. Cada una dice a la derecha qué es (*local*, el remoto, *in this stack*, *in another
  stack*); las que `gh stack add` no acepta salen al final y en gris, y el diálogo dice por qué.
  Siguen siendo sugerencias: vale cualquier otro nombre.
- **Se buscan por palabras, como en el popup de ramas del IDE**: `feat/pay` encuentra
  `feat/business-configuration-pay-runs`, y `pay`, cualquier rama con esa palabra. `/`, `.` y
  `-` siguen filtrando: antes `/` cerraba la lista y `.` insertaba la rama elegida.
- **Una rama que solo está en el remoto se adopta**: antes de `gh stack add` se crea la local
  que la sigue (`git branch --track`). Hasta ahora, escribir ese nombre creaba otra rama desde
  la capa de arriba, y el siguiente push habría pisado la del remoto. Si `add` falla, esa rama
  local se borra.

## 0.13.0 — Volver a la lista de pilas

- **Back to Stacks**, la flecha al principio de la barra de la ventana: de las capas de una
  pila a la lista de pilas locales, sin cambiar de rama. Vale también con una sola pila.
- **En el trunk ya no se entra solo en su pila.** Si de `main` sale una única pila (por
  ejemplo, tras cerrar las demás), `gh stack view` la abría y la ventana enseñaba sus capas;
  ahora enseña la lista, como cuando salen varias. En una capa se sigue abriendo su pila.
- En la lista, la pila de la rama actual lleva *HEAD*: doble clic o Enter enseña sus capas,
  sin checkout. En las demás, el doble clic hace checkout, como antes.
- Lo elegido, lista o capas, se mantiene mientras no cambie la rama, aunque la ventana se
  refresque.
- Con la lista delante, las acciones de la pila (*Add Layer*, *Publish*, *Sync*, *Rebase*,
  *Merge*, *Close*) y sus bandas esperan a que se abra, como fuera de una pila. La banda de un
  rebase parado sigue saliendo.

## 0.12.3 — Add Layer sugiere ramas existentes

- **El nombre de la capa nueva se autocompleta** con las ramas locales que gh-stack puede
  adoptar: todas menos el trunk y las capas de esta pila, y las capas de cualquier otra pila
  que siga (con esas `gh stack add` falla). Las que solo están en el remoto no salen: con ellas
  `add` crea otra rama desde la de arriba.
- Con una rama que ya existe, el diálogo avisa de que gh-stack la añade tal cual, sin rebase
  sobre la capa de arriba. La etiqueta del campo pasa de *New branch* a *Branch*.

## 0.12.2 — Nuevo nombre: Upstack

El nombre anterior ya lo usaba otro plugin del Marketplace. Sin cambios en lo que hace el
plugin.

- **Upstack** en todas partes: el nombre del plugin, su id (`com.upstack`), los paquetes, las
  acciones (`Upstack.*`), la ventana y la página de ajustes (*Settings | Version Control |
  Upstack*).
- Los ajustes se guardan en `upstack.xml`: lo que se hubiera configurado con el nombre
  anterior (la ruta de `gh`, la label final, qué hacer tras un commit) hay que volver a
  ponerlo.
- Las capturas del Marketplace y el post de Reddit, rehechos con el nombre nuevo.

## 0.12.1 — Lista para el Marketplace

Sin cambios en lo que hace el plugin.

- **La ficha del Marketplace, al día.** Las notas de versión se habían quedado en la `0.7.0`:
  ahora llegan hasta esta. La descripción añade los conflictos guiados, *Show Layer Changes*
  y *Wrong base*, el título de un PR y las capas sin rama, borrar y renombrar.
- **Diez capturas** en `docs/marketplace/`, una por funcionalidad, para la galería del
  Marketplace, y **el post para Reddit**. Salen de un repositorio de demo con una pila real de
  gh-stack y un `gh` falso para lo que sería de GitHub; las herramientas para rehacerlas están
  en `docs/marketplace/tools/`.

## 0.12.0 — Comprobar el entorno e iniciar sesión

Salió del roadmap (P4). Si faltaba `gh`, la extensión o la sesión se veía un error
genérico, y la versión de gh-stack no se miraba aunque el plugin lee el JSON y los códigos
de salida de la v0.1.1.

- **Check** en *Settings | Version Control | Upstack*: una línea por cosa comprobada, con
  su icono. La versión de `gh` y su ruta (la escrita en el campo, sin tener que aplicarla),
  la cuenta de cada host (`gh auth status --json hosts`), la versión de gh-stack, los
  remotos del repositorio y si GitHub admite pilas en él (`gh api repos/…/stacks`: un 404 es
  lo que hace salir a `gh stack` con 9). Solo lee, y cada comando queda en el Log.
- Lo que falta trae su arreglo al lado: **Install GitHub CLI**, **Install gh-stack**,
  **Upgrade gh-stack** (`gh extension upgrade gh-stack`) y **Log In…**. Al terminar se
  comprueba otra vez.
- **Log In…** inicia sesión sin terminal: `gh auth login --web --hostname <host>` pide a
  GitHub un código de un solo uso, y un diálogo lo enseña, lo copia y abre la página donde
  se escribe. Se cierra solo cuando gh tiene la sesión; cancelarlo mata a gh y no cambia
  nada. El host es el del repositorio, o github.com con un alias de `~/.ssh/config`. El
  token lo guarda gh, como siempre.
- **Sin sesión, la ventana lo dice y ofrece entrar.** Antes salía el error de `gh` tal cual
  en la banda *Pull request details unavailable*; ahora la banda dice que falta la sesión,
  con *Log In…*. Una escritura que falla por lo mismo avisa igual.
- **Aviso si gh-stack no es la v0.1.1**, una vez por versión: anterior, con *Upgrade
  gh-stack*; posterior, solo el aviso. No bloquea nada.
- El plan era abrir `gh auth login` en una pestaña de la terminal del IDE. Su API es
  experimental en la 2026.2 (y la anterior, deprecada), y no pasa el Plugin Verifier; sin
  terminal `gh auth login --web` hace lo mismo.

## 0.11.1 — El título de un PR nuevo, de su rama

- **El título propuesto de un PR nuevo es el nombre de su rama**, tal cual, en *Publish
  Stack…* y en el *Publish* de una capa. Antes era el asunto del primer commit. La
  descripción sigue saliendo de sus commits, y los dos se pueden cambiar antes de publicar.

## 0.11.0 — Capas sin rama, borrar, renombrar y publicar una capa

Salió del roadmap (P44 y parte de P16) y de lo que se pidió al usarlo: una capa sin PR en la
cima no se podía borrar, ni renombrar una rama o el título de un PR, ni publicar una capa
desde su menú.

- **Una capa cuya rama ya no está en el repositorio** se marca *Branch deleted* (o *Only on
  origin* si sigue en un remoto). gh-stack v0.1.1 la sigue listando, pero `rebase`, `sync`,
  `push` y `submit` fallan al buscarla con un error de git que no lo dice. Una banda lo
  explica, y si una escritura falla por eso, el aviso dice qué capa es.
- **Restore Branch** (menú de la capa, banda, aviso o doble clic) la recrea sin cambiar de
  rama: desde el remoto si sigue allí, si no en el último commit que gh-stack guardó (el de
  la capa al subirla, o la base de la de encima) y, si no se sabe, vacía sobre la de debajo.
- **Remove From Stack…** la saca de la pila. `gh stack modify` es la única forma en
  gh-stack v0.1.1, es interactivo y no abre la pila mientras falte la rama: se recupera la
  rama, se copia el comando y una banda azul guía el resto hasta que la capa sale. Si es la
  de arriba y no tiene PR, sale directamente, como *Delete Layer…*.
- **Delete Layer…** en la capa de arriba sin PR: `git switch` a la de debajo si estás en
  ella, `gh stack unstack --local`, `gh stack init` con las demás capas y `git branch -D`
  (y, si se marca, `git push --delete`). Desactivada, con el porqué, si hay capas fusionadas
  o en cola o si es la única capa.
- **Rename Branch…** en el menú de una capa sin PR: `gh stack unstack --local`,
  `git branch -m` y `gh stack init` con el nombre nuevo, y vuelta a la rama en la que
  estabas (`init` deja HEAD arriba). Si la rama estaba en GitHub, antes se renombra allí
  (`gh api … /branches/<rama>/rename`), que reapunta los PRs de encima, y la local pasa a
  seguir la nueva. Si algo falla, se deshacen los dos renombres y la pila vuelve a como
  estaba. Con PR se ve desactivada: GitHub cierra el PR de una rama renombrada.
- **Edit Title…** en el menú de una capa con PR y en el de la ventana Pull Requests:
  `gh pr edit <url> --title …`.
- **Publish as Draft…** y **Publish Ready for Review…** vuelven al menú de una capa sin PR,
  ahora sobre esa capa: título y descripción editables, `gh stack submit
  --auto`, `gh pr edit` y, si es lista, `gh pr ready`. Como `submit` publica todas las capas
  sin PR, solo se activan si no hay ninguna encima; las de debajo salen como draft y el
  diálogo lo dice.

## 0.10.0 — Conflictos guiados

Salió del roadmap (P12): con un rebase parado había que pulsar tres veces y no se sabía qué
capa se estaba rebasando.

- **El diálogo de conflictos se abre solo** cuando `gh stack rebase` (o su `--continue`) se
  para, con los ficheros en conflicto de ese repositorio. Si git ya reutilizó una resolución
  recordada (rerere) y no queda ninguno, no se abre nada: lo dice la banda.
- **La banda dice dónde se paró**: la capa y su posición en la pila (*feat/a, layer 1 of 3*)
  y el commit que git no pudo aplicar, con su asunto. Sale de git (`rebase-merge/head-name` y
  `REBASE_HEAD`), no del estado interno de gh-stack.
- **Cuenta los conflictos** con lo que ve el IDE. Mientras queda alguno, ofrece *Resolve
  Conflicts* y *Abort*; cuando no queda ninguno, la banda pasa a azul y el siguiente paso es
  **Continue** (`gh stack rebase --continue`), en un clic.
- **Abort pide confirmación**: `gh stack rebase --abort` devuelve todas las capas a como
  estaban, también las ya rebasadas, y se pierde lo resuelto.
- **La pila sigue en pantalla durante el rebase.** Con HEAD suelto, `gh stack view` no sabe
  en qué rama está y sale con 2; la ventana decía que la rama no estaba en ninguna pila.
  Ahora se queda la pila de antes de pararse.

## 0.9.0 — Fusionar la pila

Salió del roadmap (P9): con *Close Stack* (P15), el ciclo de vida de una pila se completa sin
salir del IDE.

- **Merge Stack…**, en la barra y en el clic derecho fuera de las filas, y **Merge Up to
  Here…** en el menú de cada capa: `gh stack merge <pr> --yes --squash|--merge|--rebase`
  fusiona en GitHub ese PR y todos los de debajo de una vez; si uno no se puede, no se
  fusiona ninguno.
- El diálogo es la confirmación. Muestra hasta qué PR se fusiona (se puede bajar), cada capa
  con su review, su CI y si entra o no, y el método. Solo ofrece los métodos que admite el
  repositorio, recuerda el último usado en el proyecto y, si nunca se usó ninguno, propone el
  que prefieres en GitHub. Si la base usa cola de merge, no se elige método: los PRs entran
  en la cola.
- Avisa de lo que GitHub comprobará al fusionar y gh-stack no mira: PRs sin aprobar, CI
  fallando o en marcha, conflictos o *Behind*. Un draft, un PR cerrado o una capa sin PR
  impide fusionar esa capa y las de encima: la opción se ve desactivada y su ayuda dice por
  qué.
- **Ningún merge de otra pila por error**: `gh stack merge N` prueba N primero como número de
  pila. Antes de lanzarlo, `gh api repos/OWNER/REPO/stacks/N` comprueba que no haya una pila
  con ese número, salvo que fusionarla entera sea exactamente lo mismo. Si la hay, o no se
  puede comprobar, no se ejecuta nada y se explica.
- Un conflicto en GitHub (salida 3) se avisa como lo que es: nada se fusionó. Ya no se
  confunde con un rebase local.
- **Sync and Prune** (`gh stack sync --prune`): en el aviso de fin y en una banda azul que se
  queda mientras haya capas fusionadas cuya rama siga en local. Borra esas ramas, rebasa el
  resto de la pila sobre el trunk y la sube.

## 0.8.0 — Cerrar una pila entera

Salió del roadmap (P15): cerrar a mano los PRs y borrar las ramas antes de deshacer la pila
dejó la pila huérfana que motivó la `0.2.0`.

- **Close Stack…**, en la barra y en el clic derecho fuera de las filas: deshace la pila,
  cierra sus PRs abiertos y borra sus ramas. El diálogo tiene una casilla por paso
  —deshacerla también en GitHub, cerrar los PRs (con comentario opcional), borrar las ramas
  del remoto, borrar las locales—, debajo de cada una los PRs y ramas que toca, y los
  comandos en el orden en que se ejecutan.
- **Orden seguro**: `gh stack unstack` primero, con las ramas aún vivas; después
  `gh pr close` de la cima hacia abajo, `git push <remoto> --delete` y `git branch -D`. Si
  estás en una de las ramas, antes se cambia al trunk.
- Si GitHub deja la pila apilada (PRs en cola o con auto-merge), gh-stack sale bien pero la
  sigue registrando: el plugin lo comprueba y para ahí, sin cerrar ni borrar nada, y lo dice.
- Las ramas remotas solo se borran si antes se cierran los PRs abiertos: borrar la rama de
  un PR abierto lo cierra sin comentario. Nunca se borra una rama que es la base de otra
  pila.
- Antes del diálogo se pregunta al remoto qué ramas tiene (`git ls-remote`). Las ramas
  locales que no coinciden con el remoto se avisan y, por defecto, no se borran.
- Todo queda en el Log; el tooltip de *Close Stack…* enseña los comandos con los datos de la
  pila.

## 0.7.0 — Cada capa, de un vistazo

Salió de revisar el roadmap tras la `0.6.0`: la consulta a GitHub ya traía la base de cada
PR y no se usaba, y faltaba ver el diff de una capa sola, que es el sentido de apilar.

- **Show Layer Changes**, en el menú de una capa: el diff del IDE con lo que añade la capa
  sobre la de debajo, lo mismo que enseña su PR. Si la de debajo avanzó después, compara
  desde su último commit común (como `git diff abajo...capa`), así lo nuevo de abajo no sale
  como si la capa lo quitara.
- **Wrong base**: si el PR de una capa apunta en GitHub a otra rama que la de debajo (se
  cambió a mano, o se fusionó la de debajo sin borrar su rama), la fila lo marca y el
  tooltip dice a cuál apunta. *Change Pull Request Base to …* se la cambia con
  `gh pr edit <url> --base <rama>`: solo ese PR, y el aviso dice cuál tenía.
- **Tamaño y conflictos**: `+120 −30` en cada capa con PR (los ficheros, en el tooltip),
  *Conflicts* si GitHub no puede fusionarla sin conflictos y *Behind* si la protección de su
  base exige ponerla al día.
- **Tooltips más estrechos** (unos 520 px): cada comando va en su bloque con fondo, como el
  código en Markdown, y las URLs en azul, como enlaces.
- El tooltip de una capa dice cuál es (`layer 2 of 3`).
- Las capas sin PR ya no dicen dos veces que no están publicadas: queda la pastilla *No PR*.
- La línea del grafo se ve en tema oscuro.
- *Check Out Stack Locally*, desde Pull Requests, enseña `#13` en el progreso y no la URL.
- Los ajustes pasan a *Settings → Version Control → Upstack*, junto a Git y GitHub.

## 0.6.0 — Qué hace cada opción y qué es lo siguiente

Salió de usar el menú de una capa: no se sabía qué hacía cada opción ni si actuaba sobre la
capa o sobre toda la pila, y tras un rebase el *Push Stack* se perdía con la notificación.

- **Cada opción explica qué hace y el comando que ejecuta** al pasar el ratón: barra,
  desplegable *Rebase*, menú de clic derecho, botones de las bandas y opciones de los
  diálogos. El comando lleva los datos reales (`gh pr ready <url>`, `git checkout <rama>`) y
  sale de los mismos `GhCommands` que se ejecutan. En la barra, el tooltip enseñaba solo el
  nombre.
- La lista vacía enseña en gris, debajo de cada enlace, el comando que ejecuta.
- Los botones de notificaciones y de diálogos sí/no no admiten tooltip: el comando va en el
  texto (rerere, *Forget/Recreate*, *Publish Ready*, conflictos, label final que falta).
- **El menú de una capa solo tiene lo de esa capa**, sin *Stack* en el nombre. *Add Layer on
  Top of Stack…* y los tres *Publish Stack* salen al hacer clic derecho fuera de las filas o
  sobre la base, y en la barra. gh-stack no publica una capa suelta.
- **Tras un rebase, una banda azul ofrece *Push Stack*** con las capas que cambiaron solo en
  local. Se va sola al subirlas (push, sync o publish) o cuando cada rama coincide con su
  remota, también tras un push desde la terminal.
- El clic derecho es un menú de lista (hace falta para los tooltips). En el menú *Stack* de
  Pull Requests, que es del plugin GitHub, la explicación solo sale en la barra de estado.

## 0.5.0 — Llevar un cambio hacia arriba sin traer el trunk

Salió de usar el plugin: tras arreglar algo en una capa intermedia, *Rebase Stack* ejecutaba
`gh stack rebase` entero. Eso trae el trunk y rebasa la capa de abajo sobre él, así que cada
capa se comía también los conflictos con lo nuevo de `main`, no solo los del arreglo.

- **Rebase Upstack** (`gh stack rebase --upstack --no-trunk`): lleva los commits de una capa
  a las de encima, sin fetch y sin tocar el trunk. Solo salen los conflictos que causa ese
  cambio. Sin `--no-trunk`, desde la capa de abajo gh-stack rebasaría también sobre el trunk.
- **Tras un commit del IDE** en una capa que no es la cima, un aviso ofrece el rebase
  upstack o *Always After Commit*. En *Settings → Tools → Upstack* se elige: preguntar,
  hacerlo sin preguntar (solo con el árbol limpio; si no, avisa) o nada.
- **La banda *needs rebase*** separa los dos casos. Si hay capas que ya no parten de la de
  debajo, propone el upstack: desde la capa actual si está a su altura o por debajo; si no,
  hace checkout de la primera atrasada y vuelve al terminar. Si la capa de abajo se quedó
  atrás del trunk, eso solo lo arregla *Rebase Whole Stack onto main*. La primera vez, un
  *Got it* explica la diferencia.
- **Rebase** en la barra es un desplegable: upstack desde la capa actual, pila entera,
  downstack (`--downstack`) y capas entre sí (`--no-trunk`). Cada capa tiene *Rebase
  Upstack from Here*.
- **Push al terminar**: un rebase cambia las ramas solo en local. El aviso de fin, también
  el de *Continue Rebase*, ofrece *Push Stack* (`gh stack push`).
- **git rerere**: gh-stack pregunta si activarlo antes de rebasar, pero solo en una terminal
  interactiva, así que desde el plugin nunca llegaba a preguntarse. El primer rebase de cada
  repositorio hace la misma pregunta y guarda la respuesta en las mismas claves
  (`rerere.enabled` y `rerere.autoupdate`, o `gh-stack.rerere-declined`): ni la terminal ni
  el IDE vuelven a preguntar.
- *Resolve Conflicts…* sin ficheros en conflicto (rerere ya aplicó una resolución recordada)
  ofrece *Continue Rebase* en el mismo aviso.

## 0.4.0 — Publicar decidiendo PR a PR

`gh stack submit --auto` crea los PRs nuevos como draft con títulos generados, y `--open`
marca listos todos los de la pila, también los drafts que ya existían. Para dejar listo uno
solo había que publicar como draft y marcarlo después.

- **Publish Stack…**: una fila por capa, con el grafo de la ventana. En cada una, si queda
  lista para review o como draft; en las nuevas, además, el título y la descripción del PR,
  propuestos a partir de sus commits. Se ejecuta `gh stack submit --auto` y después un
  `gh pr edit` por PR nuevo y un `gh pr ready` (o `--undo`) por cada cambio. La vista previa
  y el Log enseñan la secuencia entera.
- Las acciones de toda la pila dicen *Stack*: *Add Layer on Top of Stack…*, *Publish Stack
  as Drafts* y *Publish Stack Ready for Review…*. En el menú de una capa parecía que solo
  actuaban sobre ella.
- Todas las acciones del menú de una capa tienen icono, también en el menú *Stack* de la
  ventana Pull Requests.
- El clic derecho abre el menú de la fila que está bajo el ratón (la selecciona) y, fuera
  de las filas, el de la pila (quita la selección). Antes enseñaba el de la fila que
  estuviera seleccionada.

## 0.3.0 — Una rama que está en dos pilas

Desde que la base puede ser cualquier rama, una capa de una pila puede ser la base de otra.
En esa rama `gh stack view --json` sale con código 6 (*belongs to multiple stacks*) y la
ventana decía que no estaba en ninguna pila. Pasa lo mismo en la base de varias pilas, como
`main` con dos pilas encima.

- La ventana dice en cuántas pilas está la rama y las lista primero, con nodo relleno y
  *HEAD*. El tooltip dice si la rama es su base o qué capa es. Debajo siguen las demás pilas
  locales.
- Abrir una la saca desde su capa más alta que no sea también base de otra pila, que es
  desde donde gh-stack la puede enseñar. Si no le queda ninguna (una pila de una sola capa
  con otra pila encima), el tooltip lo explica.
- La lista de pilas fuera de una pila aplica la misma regla: antes, abrir una pila cuya cima
  era base de otra llevaba a una rama en la que gh-stack no enseñaba nada.
- *New Stack* desde una rama así hace antes checkout de la base de su pila, como desde
  cualquier otra capa: gh-stack no deja empezar una pila desde una capa (código 5).

## 0.2.1 — Textos que se ajustan al ancho del diálogo

- *New Stack*: el aviso de que estás en una capa de otra pila y la vista previa de
  comandos ya no ensanchan el diálogo. Se parten en líneas a su ancho y crecen hacia abajo.
- La vista previa de comandos hace lo mismo en *Add Layer* y *Labels*. Se sigue pudiendo
  seleccionar y copiar, y no es una parada de Tab.

## 0.2.0 — Pilas cuyas ramas ya no existen

Salió de usar el plugin en un repositorio real. Se cerró un PR y se borró su rama, pero
gh-stack siguió registrando la pila: no se podía sacar (`pathspec did not match`) ni
reutilizar sus nombres en una pila nueva (`already exists in a stack`).

- Las pilas locales se muestran con lo que queda de sus ramas. Si no queda ninguna, se
  marcan *Branches deleted*; si solo están en el remoto, *Only on remote*, y se traen con
  `gh stack checkout`. Si queda alguna en local, se usa el checkout del IDE.
- **Forget Stack** deja de seguir en local una pila sin ramas. GitHub y el árbol de trabajo
  no se tocan (ver *Decisiones* en [docs/manual.md](docs/manual.md#decisiones)).
- **Recreate on Another Base…** la olvida y abre *New Stack* con las mismas capas: se elige
  la base y se recuperan las ramas en su último commit conocido.
- *New Stack*:
  - Si una capa lleva el nombre que retiene una pila sin ramas, la olvida antes y ofrece
    recuperar la rama.
  - Si la retiene una pila activa, lo dice antes de ejecutar nada.
  - La secuencia completa se ve en la vista previa, un comando por línea.
- *New Stack* enseña la pila resultante como grafo (capas nuevas y adoptadas, y la base) y
  agrupa las bases en locales y solo remotas.
- Si una secuencia se corta a medias, se deshace exactamente lo que hizo (`Plan.cleanup`).
- Corregido: un remoto con alias SSH (`git@github-personal:org/repo`) ahora se empareja con
  sus PRs de `github.com`.
- Build: desactivada la caché de build de Gradle, que devolvía clases de test compiladas
  contra firmas viejas.

## 0.1.0 — Primera versión

- Ventana Stacks: la pila como grafo desde la capa superior hasta la base, con PR, draft o
  listo, labels, review, CI, HEAD y *needs rebase*.
- Nueva pila sobre cualquier rama, añadir capa, publicar como drafts o listos para revisión,
  sync y rebase con conflictos.
- Listo/draft, labels y `stack-final` desde la pila y desde los menús de la ventana Pull
  Requests, sin API interna.
- Pestaña Log y el comando exacto en cada diálogo.
