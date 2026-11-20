<?php

namespace App\Email;

use App\Models\AcademicProduct;
use App\Models\AcademicProductFile;
use App\Models\ExtensionRecord;
use App\Models\News;
use App\Models\ResearchProject;
use App\Models\User;
use App\Services\AcademicProductEditorialService;
use App\Services\AcademicProductFileService;
use App\Services\AcademicProductService;
use App\Services\CatalogTaxonomyService;
use App\Services\ExtensionRecordService;
use App\Services\NewsService;
use App\Services\RepositoryMetricsService;
use App\Services\ResearchProjectService;
use App\Services\UserAccountService;
use Illuminate\Http\UploadedFile;
use Illuminate\Support\Facades\Validator;
use JsonException;

class CommandRegistry
{
    public const INVENTORY = [
        'AYUDA' => [0, 0, 'public'], 'BUSCAR' => [1, 6, 'public'], 'DETALLE' => [1, 1, 'public'],
        'NOTICIAS' => [0, 0, 'public'], 'BUSCAR_NOTICIAS' => [1, 1, 'public'], 'NOTICIA_DETALLE' => [1, 1, 'public'],
        'MISPRODUCTOS' => [0, 0, 'member'], 'REPORTE' => [0, 0, 'administrator'],
        'REPORTE_NEGOCIO' => [0, 0, 'administrator'], 'REPORTE_ACCESO' => [0, 0, 'administrator'],
        'USUARIOS_LISTAR' => [0, 0, 'administrator'], 'USUARIO_CREAR' => [1, 1, 'administrator'], 'USUARIO_ACTUALIZAR' => [2, 2, 'administrator'],
        'NOTICIAS_BORRADORES' => [0, 0, 'administrator'], 'NOTICIA_CREAR' => [1, 1, 'administrator'], 'NOTICIA_ACTUALIZAR' => [2, 2, 'administrator'], 'NOTICIA_PUBLICAR' => [1, 1, 'administrator'],
        'PRODUCTO_CREAR' => [1, 1, 'member'], 'PRODUCTO_ACTUALIZAR' => [2, 2, 'member'], 'CLASIFICACIONES' => [0, 0, 'member'],
        'TIPO_PRODUCTO_CREAR' => [1, 1, 'administrator'], 'TIPO_PRODUCTO_ACTUALIZAR' => [2, 2, 'administrator'],
        'LINEA_INVESTIGACION_CREAR' => [1, 1, 'administrator'], 'LINEA_INVESTIGACION_ACTUALIZAR' => [2, 2, 'administrator'],
        'AREA_TEMATICA_CREAR' => [1, 1, 'administrator'], 'AREA_TEMATICA_ACTUALIZAR' => [2, 2, 'administrator'],
        'MIS_PROYECTOS' => [0, 0, 'member'], 'PROYECTO_CREAR' => [1, 1, 'member'], 'PROYECTO_ACTUALIZAR' => [2, 2, 'member'],
        'MIS_EXTENSIONES' => [0, 0, 'member'], 'EXTENSION_CREAR' => [1, 1, 'member'], 'EXTENSION_ACTUALIZAR' => [2, 2, 'member'],
        'TIPOS_EXTENSION' => [0, 0, 'member'], 'TIPO_EXTENSION_CREAR' => [1, 1, 'administrator'], 'TIPO_EXTENSION_ACTUALIZAR' => [2, 2, 'administrator'],
        'USUARIO_ACTIVAR' => [1, 1, 'administrator'], 'USUARIO_DESACTIVAR' => [1, 1, 'administrator'],
        'PRODUCTO_ENVIAR_REVISION' => [1, 1, 'member'], 'PRODUCTO_REVISAR_COLA' => [0, 0, 'administrator'],
        'PRODUCTO_OBSERVAR' => [2, 2, 'administrator'], 'PRODUCTO_RECHAZAR' => [2, 2, 'administrator'],
        'PRODUCTO_APROBAR' => [1, 1, 'administrator'], 'PRODUCTO_PUBLICAR' => [1, 1, 'administrator'], 'PRODUCTO_HISTORIAL' => [1, 1, 'member'],
        'ARCHIVOS_PRODUCTO' => [1, 1, 'member'], 'ARCHIVO_SUBIR' => [2, 2, 'member'], 'ARCHIVO_PRINCIPAL' => [2, 2, 'member'],
        'ARCHIVO_ARCHIVAR' => [2, 2, 'member'], 'ARCHIVO_DESCARGAR' => [1, 1, 'public'],
    ];

    public function __construct(
        private AcademicProductService $products, private RepositoryMetricsService $metrics, private NewsService $news,
        private UserAccountService $users, private CatalogTaxonomyService $taxonomy,
        private ResearchProjectService $projects, private ExtensionRecordService $extensions,
        private AcademicProductEditorialService $editorial, private AcademicProductFileService $productFiles,
    ) {}

    public function execute(string $command, array $parameters, ?User $actor, array $attachments = [], ?callable $journal = null, ?array &$outboxAttachment = null): string
    {
        [$minimum, $maximum, $access] = self::INVENTORY[$command];
        if (count($parameters) < $minimum || count($parameters) > $maximum) {
            throw new EmailRejection('parameters');
        }
        if ($access !== 'public' && (! $actor?->is_active || ($access === 'administrator' && ! $actor->isAdministrator()))) {
            throw new EmailRejection('forbidden');
        }
        if ($command === 'ARCHIVO_DESCARGAR' && $actor !== null) {
            throw new EmailRejection('forbidden');
        }

        return match ($command) {
            'AYUDA' => $this->help(),
            'BUSCAR' => $this->search($parameters), 'DETALLE' => $this->detail($parameters[0]),
            'NOTICIAS', 'BUSCAR_NOTICIAS' => $this->newsList($parameters[0] ?? null), 'NOTICIA_DETALLE' => $this->publicNewsDetail($parameters[0]),
            'MISPRODUCTOS' => $this->owned($actor), 'REPORTE' => $this->report(),
            'REPORTE_NEGOCIO' => $this->businessReport(), 'REPORTE_ACCESO' => $this->accessReport(),
            'USUARIOS_LISTAR' => $this->userList(), 'USUARIO_CREAR' => $this->userCreate($parameters[0]), 'USUARIO_ACTUALIZAR' => $this->userUpdate($parameters[0], $parameters[1]),
            'NOTICIAS_BORRADORES' => $this->adminNewsList(), 'NOTICIA_CREAR' => $this->newsCreate($parameters[0]), 'NOTICIA_ACTUALIZAR' => $this->newsUpdate($parameters[0], $parameters[1]), 'NOTICIA_PUBLICAR' => $this->newsPublish($parameters[0]),
            'PRODUCTO_CREAR' => $this->productCreate($actor, $parameters[0]), 'PRODUCTO_ACTUALIZAR' => $this->productUpdate($actor, $parameters[0], $parameters[1]), 'CLASIFICACIONES' => $this->classifications(),
            'TIPO_PRODUCTO_CREAR' => $this->taxonomyChange('product-types', null, $parameters[0]), 'TIPO_PRODUCTO_ACTUALIZAR' => $this->taxonomyChange('product-types', $parameters[0], $parameters[1]),
            'LINEA_INVESTIGACION_CREAR' => $this->taxonomyChange('research-lines', null, $parameters[0]), 'LINEA_INVESTIGACION_ACTUALIZAR' => $this->taxonomyChange('research-lines', $parameters[0], $parameters[1]),
            'AREA_TEMATICA_CREAR' => $this->taxonomyChange('subject-areas', null, $parameters[0]), 'AREA_TEMATICA_ACTUALIZAR' => $this->taxonomyChange('subject-areas', $parameters[0], $parameters[1]),
            'MIS_PROYECTOS' => $this->projectList($actor), 'PROYECTO_CREAR' => $this->projectCreate($actor, $parameters[0]), 'PROYECTO_ACTUALIZAR' => $this->projectUpdate($actor, $parameters[0], $parameters[1]),
            'MIS_EXTENSIONES' => $this->extensionList($actor), 'EXTENSION_CREAR' => $this->extensionCreate($actor, $parameters[0]), 'EXTENSION_ACTUALIZAR' => $this->extensionUpdate($actor, $parameters[0], $parameters[1]),
            'TIPOS_EXTENSION' => $this->extensionTypes(), 'TIPO_EXTENSION_CREAR' => $this->extensionTypeChange(null, $parameters[0]), 'TIPO_EXTENSION_ACTUALIZAR' => $this->extensionTypeChange($parameters[0], $parameters[1]),
            'USUARIO_ACTIVAR', 'USUARIO_DESACTIVAR' => $this->userActivation($command, $parameters[0]),
            'PRODUCTO_ENVIAR_REVISION' => $this->submitProduct($actor, $parameters[0]), 'PRODUCTO_REVISAR_COLA' => $this->reviewQueue(),
            'PRODUCTO_OBSERVAR', 'PRODUCTO_RECHAZAR' => $this->reviewProduct($actor, $command, $parameters[0], $parameters[1]),
            'PRODUCTO_APROBAR', 'PRODUCTO_PUBLICAR' => $this->publishWorkflow($actor, $command, $parameters[0]),
            'PRODUCTO_HISTORIAL' => $this->productHistory($actor, $parameters[0]),
            'ARCHIVOS_PRODUCTO' => $this->productFileList($actor, $parameters[0]),
            'ARCHIVO_PRINCIPAL', 'ARCHIVO_ARCHIVAR' => $this->manageProductFile($actor, $command, $parameters[0], $parameters[1]),
            'ARCHIVO_SUBIR' => $this->uploadProductFile($actor, $parameters[0], $parameters[1], $attachments, $journal),
            'ARCHIVO_DESCARGAR' => $this->downloadPending($parameters[0], $outboxAttachment),
        };
    }

    private function object(string $json, array $allowed, array $rules): array
    {
        try {
            $data = json_decode($json, true, 12, JSON_THROW_ON_ERROR);
        } catch (JsonException) {
            throw new EmailRejection('parameters');
        }
        if (! is_array($data) || array_is_list($data) || array_diff(array_keys($data), $allowed)) {
            throw new EmailRejection('parameters');
        }
        foreach ($data['researchers'] ?? [] as $researcher) {
            if (! is_array($researcher) || array_is_list($researcher) || array_diff(array_keys($researcher), ['name', 'career_unit'])) {
                throw new EmailRejection('parameters');
            }
        }
        foreach (['authors', 'keywords', 'researchers', 'product_codes', 'participants'] as $listField) {
            if (array_key_exists($listField, $data) && ! array_is_list($data[$listField])) {
                throw new EmailRejection('parameters');
            }
        }
        $validator = Validator::make($data, $rules);
        if ($validator->fails()) {
            throw new EmailRejection('parameters');
        }

        return $data;
    }

    private function help(): string
    {
        return implode("\n", [
            'AYUDA[] — público — ayuda',
            'BUSCAR["texto","página","año","tipo","línea","área"] — público — CU3/CU6; publicados',
            'DETALLE["código AP"] — público — CU3/CU7; publicado',
            'NOTICIAS[] / BUSCAR_NOTICIAS["texto"] / NOTICIA_DETALLE["slug"] — público — CU2; solo publicadas',
            'MISPRODUCTOS[] — admin/docente/estudiante firmado — CU3; propios',
            'REPORTE[] / REPORTE_NEGOCIO[] / REPORTE_ACCESO[] — admin firmado — CU8; resumen, negocio y acceso acotados',
            'USUARIOS_LISTAR[] — admin firmado — CU1',
            'USUARIO_CREAR["{name,email,role}"] — admin firmado — CU1; role docente/estudiante, sin clave',
            'USUARIO_ACTUALIZAR["id","{name?,email?,role?,is_active?}"] — admin firmado — CU1',
            'USUARIO_ACTIVAR["id"] / USUARIO_DESACTIVAR["id"] — admin firmado — CU1',
            'NOTICIAS_BORRADORES[] — admin firmado — CU2',
            'NOTICIA_CREAR["{title,body,summary?}"] — admin firmado — CU2',
            'NOTICIA_ACTUALIZAR["id","{title?,body?,summary?}"] / NOTICIA_PUBLICAR["id"] — admin firmado — CU2',
            'PRODUCTO_CREAR["{title,product_type_id,research_line_id,subject_area_id,authors,career_unit,production_year,summary,keywords}"] — rol académico firmado — CU3',
            'PRODUCTO_ACTUALIZAR["id","{campos editables de producto}"] — rol académico firmado — CU3',
            'CLASIFICACIONES[] — rol académico firmado — CU3',
            'TIPO_PRODUCTO_CREAR/ACTUALIZAR, LINEA_INVESTIGACION_CREAR/ACTUALIZAR, AREA_TEMATICA_CREAR/ACTUALIZAR["{name,group?,is_active?}"] — admin firmado — CU3',
            'MIS_PROYECTOS[] — rol académico firmado — CU4; propios',
            'PROYECTO_CREAR["{research_line_id,title,researchers,start_date,end_date?,summary,product_codes?}"] / PROYECTO_ACTUALIZAR["id","{campos editables}"] — rol académico firmado — CU4',
            'MIS_EXTENSIONES[] — rol académico firmado — CU4; propias',
            'EXTENSION_CREAR["{extension_type_id,title,organization_name,start_date,end_date?,summary,participants?}"] / EXTENSION_ACTUALIZAR["id","{campos editables}"] — rol académico firmado — CU4',
            'TIPOS_EXTENSION[] — rol académico firmado — CU4',
            'TIPO_EXTENSION_CREAR["{name,is_active?}"] / TIPO_EXTENSION_ACTUALIZAR["id","{name,is_active?}"] — admin firmado — CU4',
            'PRODUCTO_ENVIAR_REVISION["code"] / PRODUCTO_HISTORIAL["code"] — propietario/admin firmado — CU5',
            'PRODUCTO_REVISAR_COLA[] / PRODUCTO_OBSERVAR["code","note"] / PRODUCTO_RECHAZAR["code","note"] / PRODUCTO_APROBAR["code"] / PRODUCTO_PUBLICAR["code"] — admin firmado — CU5',
            'ARCHIVOS_PRODUCTO["code"] / ARCHIVO_PRINCIPAL["code","file_id"] / ARCHIVO_ARCHIVAR["code","file_id"] — propietario/admin firmado — CU5',
            'ARCHIVO_SUBIR["code","true|false"] — propietario/admin firmado local — CU5; un adjunto de fixture, metadatos únicamente',
            'ARCHIVO_DESCARGAR["published_product_code"] — anónimo — CU7; referencia de archivo publicada en outbox local, sin bytes',
            'Objetos: parámetros JSON como cadena; ? = opcional. Resto de campos, longitudes, límites y ejemplos: inf513-proyecto1/EMAIL_COMMANDS.md.',
            'Comandos privados solo funcionan en el adaptador local firmado de desarrollo/pruebas; no son autenticación de correo de producción.',
        ]);
    }

    private function mutation(string $json, array $allowed, array $rules, array $required = []): array
    {
        $data = $this->object($json, $allowed, $rules);
        foreach ($required as $key) {
            if (! array_key_exists($key, $data)) {
                throw new EmailRejection('parameters');
            }
        }

        return $data;
    }

    private function id(string $value): int
    {
        if (! preg_match('/\A[1-9][0-9]{0,8}\z/D', $value)) {
            throw new EmailRejection('parameters');
        }

        return (int) $value;
    }

    private function search(array $parameters): string
    {
        $page = $parameters[1] ?? '1';
        if (! preg_match('/\A[1-9][0-9]{0,2}\z/D', $page)) {
            throw new EmailRejection('parameters');
        }
        $filters = ['search' => trim($parameters[0]), 'page' => (int) $page, 'per_page' => 10];
        foreach ([2 => 'year', 3 => 'product_type_id', 4 => 'research_line_id', 5 => 'subject_area_id'] as $i => $key) {
            if (! isset($parameters[$i]) || $parameters[$i] === '') {
                continue;
            }
            if (! preg_match('/\A[1-9][0-9]{0,5}\z/D', $parameters[$i])) {
                throw new EmailRejection('parameters');
            }
            $filters[$key] = (int) $parameters[$i];
        }
        if (isset($filters['year']) && ($filters['year'] < 1900 || $filters['year'] > (int) now()->format('Y'))) {
            throw new EmailRejection('parameters');
        }
        $results = $this->products->searchPublished($filters);
        $lines = ["Productos publicados: {$results->total()}. Página {$page}."];
        foreach ($results->items() as $item) {
            $lines[] = $item['code'].' | '.$this->text($item['title'], 200).' | '.$item['production_year'];
        }

        return implode("\n", $lines);
    }

    private function newsList(?string $search): string
    {
        if ($search !== null && strlen($search) > 150) {
            throw new EmailRejection('parameters');
        }
        $items = $this->news->listPublished($search === null ? null : trim($search))->take(10);
        $lines = ['Noticias publicadas (máximo 10):'];
        foreach ($items as $item) {
            $lines[] = $this->text($item->title, 120).' | '.$this->text($item->slug, 100).' | '.$this->text($item->summary ?? '', 150);
        }

        return implode("\n", $lines);
    }

    private function detail(string $code): string
    {
        if (! preg_match('/\AAP-[A-Z0-9]{26}\z/D', $code)) {
            throw new EmailRejection('parameters');
        }
        $p = $this->products->publicByCode($code);

        return implode("\n", ['Código: '.$p['code'], 'Título: '.$this->text($p['title'], 180), 'Año: '.$p['production_year'], 'Resumen: '.$this->text($p['summary'], 500), 'Palabras clave: '.$this->text(implode(', ', array_slice($p['keywords'], 0, 10)), 300), 'Autores: '.$this->text(implode(', ', $p['authors']->take(10)->all()), 300), 'Clasificación: '.$this->text($p['product_type']->name.' / '.$p['research_line']->name.' / '.$p['subject_area']->name, 200), 'Adjuntos y descarga por correo pendientes.']);
    }

    private function publicNewsDetail(string $slug): string
    {
        if (! preg_match('/\A[a-z0-9]+(?:-[a-z0-9]+){0,15}\z/D', $slug)) {
            throw new EmailRejection('parameters');
        }
        $news = $this->news->publishedBySlug($slug);
        if (! $news) {
            abort(404);
        }

        return implode("\n", ['Noticia publicada: '.$this->text($news->title, 180), 'Resumen: '.$this->text($news->summary ?? '', 400), 'Fecha: '.$news->published_at?->toDateString()]);
    }

    private function owned(User $actor): string
    {
        $items = $this->products->ownFirstPage($actor);
        $lines = ['Mis productos (máximo 10):'];
        foreach ($items as $p) {
            $lines[] = $p->code.' | '.$this->text($p->title, 180).' | '.$p->status;
        }

        return implode("\n", $lines);
    }

    private function report(): string
    {
        $r = $this->metrics->summary();

        return implode("\n", ['Resumen del repositorio:', 'Productos: '.$r['academic_products_total'], 'Publicados: '.$r['published_products'], 'Proyectos de investigación: '.$r['research_projects'], 'Registros de extensión: '.$r['extension_records']]);
    }

    private function businessReport(): string
    {
        $report = $this->metrics->reports()['business'];
        $lines = ['Reporte de negocio (agregado):', 'Productos: '.$report['academic_products_total'], 'Publicados: '.$report['published_products'],
            'Proyectos de investigación: '.$report['research_projects'], 'Registros de extensión: '.$report['extension_records'], 'Por estado:'];
        foreach ($report['by_status']->take(20) as $status => $count) {
            $lines[] = $this->text((string) $status, 40).' | '.(int) $count;
        }
        $lines[] = 'Por tipo (máximo 20):';
        foreach ($report['by_type']->take(20) as $row) {
            $lines[] = $this->text((string) $row->name, 80).' | '.(int) $row->total;
        }
        $lines[] = 'Por año (máximo 30):';
        foreach ($report['by_year']->take(30) as $row) {
            $lines[] = (int) $row->production_year.' | '.(int) $row->total;
        }

        return mb_strcut(implode("\n", $lines), 0, 18000, 'UTF-8');
    }

    private function accessReport(): string
    {
        $report = $this->metrics->reports()['access'];
        $lines = ['Reporte de acceso (agregado; sin PII ni direcciones IP):', 'Inicios aceptados: '.(int) $report['accepted_logins'],
            'Inicios fallidos: '.(int) $report['failed_logins'], 'Visitas por página (máximo 20):'];
        foreach (collect($report['page_visits'])->sortKeys()->take(20) as $key => $count) {
            $lines[] = $this->text((string) $key, 60).' | '.(int) $count;
        }
        foreach ([['most_viewed_products', 'Más vistos'], ['most_downloaded_products', 'Más descargados']] as [$key, $label]) {
            $lines[] = $label.' (máximo 10):';
            foreach ($report[$key]->take(10) as $product) {
                $lines[] = $this->text((string) $product['code'], 32).' | '.$this->text((string) $product['title'], 100)
                    .' | visitas '.(int) $product['views'].' | descargas '.(int) $product['downloads'];
            }
        }

        return mb_strcut(implode("\n", $lines), 0, 18000, 'UTF-8');
    }

    private function userList(): string
    {
        $lines = ['Usuarios (máximo 20):'];
        foreach ($this->users->list()->take(20) as $u) {
            $lines[] = "{$u->id} | ".$this->text($u->name, 80)." | {$u->email} | {$u->role} | ".($u->is_active ? 'activo' : 'inactivo');
        }

        return implode("\n", $lines);
    }

    private function userCreate(string $json): string
    {
        $a = $this->mutation($json, ['name', 'email', 'role'], ['name' => 'required|string|max:120', 'email' => 'required|email:rfc|max:254', 'role' => 'required|in:teacher,student'], ['name', 'email', 'role']);
        $a['password'] = bin2hex(random_bytes(32));
        $u = $this->users->create($a);

        return "Usuario {$u->id} creado como {$u->role}. La clave no se entrega por correo; provisionar acceso fuera de banda.";
    }

    private function userUpdate(string $id, string $json): string
    {
        $a = $this->mutation($json, ['name', 'email', 'role', 'is_active'], ['name' => 'sometimes|required|string|max:120', 'email' => 'sometimes|required|email:rfc|max:254|unique:users,email,'.$this->id($id), 'role' => 'sometimes|required|in:teacher,student', 'is_active' => 'sometimes|boolean']);
        if (! $a) {
            throw new EmailRejection('parameters');
        }
        $u = $this->users->update(User::query()->findOrFail($this->id($id)), $a);

        return "Usuario {$u->id} actualizado; rol {$u->role}, ".($u->is_active ? 'activo' : 'inactivo').'.';
    }

    private function adminNewsList(): string
    {
        $lines = ['Noticias administrativas (máximo 10):'];
        foreach ($this->news->listForAdministration()->take(10) as $n) {
            $lines[] = "{$n->id} | {$n->status} | ".$this->text($n->title, 150);
        }

        return implode("\n", $lines);
    }

    private function newsCreate(string $json): string
    {
        $a = $this->mutation($json, ['title', 'summary', 'body'], ['title' => 'required|string|max:180', 'summary' => 'nullable|string|max:500', 'body' => 'required|string|max:4000'], ['title', 'body']);
        $n = $this->news->create($a + ['status' => 'draft']);

        return "Borrador de noticia {$n->id} creado.";
    }

    private function newsUpdate(string $id, string $json): string
    {
        $a = $this->mutation($json, ['title', 'summary', 'body'], ['title' => 'sometimes|required|string|max:180', 'summary' => 'sometimes|nullable|string|max:500', 'body' => 'sometimes|required|string|max:4000']);
        if (! $a) {
            throw new EmailRejection('parameters');
        }
        $n = News::query()->findOrFail($this->id($id));
        abort_unless($n->status === 'draft', 409);
        $n = $this->news->update($n, $a);

        return "Borrador de noticia {$n->id} actualizado.";
    }

    private function newsPublish(string $id): string
    {
        $n = $this->news->publish(News::query()->findOrFail($this->id($id)));

        return "Noticia {$n->id} publicada.";
    }

    private function productCreate(User $actor, string $json): string
    {
        $a = $this->productFields($json, true);
        $p = $this->products->create($actor, $a);

        return "Producto borrador creado: {$p->code}.";
    }

    private function productUpdate(User $actor, string $id, string $json): string
    {
        $a = $this->productFields($json, false);
        $p = $this->products->update($actor, AcademicProduct::query()->findOrFail($this->id($id)), $a);

        return "Producto borrador actualizado: {$p->code}.";
    }

    private function productFields(string $json, bool $create): array
    {
        $fields = ['title', 'product_type_id', 'research_line_id', 'subject_area_id', 'authors', 'career_unit', 'production_year', 'summary', 'keywords'];
        $rules = ['title' => ($create ? 'required' : 'sometimes|required').'|string|max:180', 'product_type_id' => ($create ? 'required' : 'sometimes|required').'|integer|min:1', 'research_line_id' => ($create ? 'required' : 'sometimes|required').'|integer|min:1', 'subject_area_id' => ($create ? 'required' : 'sometimes|required').'|integer|min:1', 'authors' => ($create ? 'required' : 'sometimes|required').'|array|min:1|max:10', 'authors.*' => 'string|max:100', 'career_unit' => ($create ? 'required' : 'sometimes|required').'|string|max:120', 'production_year' => ($create ? 'required' : 'sometimes|required').'|integer|min:1900|max:'.now()->year, 'summary' => ($create ? 'required' : 'sometimes|required').'|string|max:2000', 'keywords' => ($create ? 'required' : 'sometimes|required').'|array|max:10', 'keywords.*' => 'string|max:60'];
        $data = $this->mutation($json, $fields, $rules, $create ? $fields : []);
        if (! $create && $data === []) {
            throw new EmailRejection('parameters');
        }

        return $data;
    }

    private function classifications(): string
    {
        $sets = $this->taxonomy->listForSelection();
        $lines = ['Clasificaciones activas (máximo 20 por grupo):'];
        foreach ($sets as $key => $items) {
            foreach ($items->take(20) as $i) {
                $lines[] = $key.' | '.$i->id.' | '.$this->text($i->name, 100);
            }
        }

        return implode("\n", $lines);
    }

    private function taxonomyChange(string $taxonomy, ?string $id, string $json): string
    {
        $allowed = $taxonomy === 'product-types' ? ['name', 'group', 'is_active'] : ['name', 'is_active'];
        $rules = ['name' => 'required|string|max:120', 'group' => 'sometimes|nullable|string|max:80', 'is_active' => 'sometimes|boolean'];
        $a = $this->mutation($json, $allowed, $rules, ['name']);
        $item = $id === null ? $this->taxonomy->create($taxonomy, $a) : $this->taxonomy->update($taxonomy, $this->id($id), $a);

        return "Clasificación {$item->id} guardada (".(! empty($a['is_active']) ? 'activa' : (array_key_exists('is_active', $a) ? 'inactiva' : 'sin cambio')).').';
    }

    private function projectList(User $actor): string
    {
        $items = $this->projects->paginate($actor, 10);
        $lines = ['Proyectos propios (máximo 10):'];
        foreach ($items->items() as $p) {
            $lines[] = $p->id.' | '.$this->text($p->title, 120).' | '.$p->status;
        }

        return implode("\n", $lines);
    }

    private function projectCreate(User $actor, string $json): string
    {
        $a = $this->projectFields($json, true);
        $p = $this->projects->create($actor, $a);

        return "Proyecto borrador {$p->id} creado.";
    }

    private function projectUpdate(User $actor, string $id, string $json): string
    {
        $a = $this->projectFields($json, false);
        $p = $this->projects->update($actor, ResearchProject::query()->findOrFail($this->id($id)), $a);

        return "Proyecto {$p->id} actualizado.";
    }

    private function projectFields(string $json, bool $create): array
    {
        $required = ['research_line_id', 'title', 'researchers', 'start_date', 'summary'];
        $data = $this->mutation($json, [...$required, 'product_codes', 'end_date'], ['research_line_id' => ($create ? 'required' : 'sometimes|required').'|integer|min:1', 'title' => ($create ? 'required' : 'sometimes|required').'|string|max:180', 'researchers' => ($create ? 'required' : 'sometimes|required').'|array|min:1|max:10', 'researchers.*.name' => 'required|string|max:100', 'researchers.*.career_unit' => 'nullable|string|max:100', 'start_date' => ($create ? 'required' : 'sometimes|required').'|date_format:Y-m-d', 'end_date' => 'nullable|date_format:Y-m-d', 'summary' => ($create ? 'required' : 'sometimes|required').'|string|max:1500', 'product_codes' => 'sometimes|array|max:10', 'product_codes.*' => 'string|regex:/\AAP-[A-Z0-9]{26}\z/'], $create ? $required : []);
        if (! $create && $data === []) {
            throw new EmailRejection('parameters');
        }
        if (array_key_exists('product_codes', $data)) {
            $ids = [];
            foreach ($data['product_codes'] as $code) {
                $product = AcademicProduct::query()->where('code', $code)->first();
                if (! $product) {
                    throw new EmailRejection('parameters');
                }
                $ids[] = $product->id;
            }
            unset($data['product_codes']);
            $data['product_ids'] = $ids;
        }

        return $data;
    }

    private function extensionList(User $actor): string
    {
        $items = $this->extensions->paginate($actor, 10);
        $lines = ['Registros propios de extensión (máximo 10):'];
        foreach ($items->items() as $e) {
            $lines[] = $e->id.' | '.$this->text($e->title, 120).' | '.$e->status;
        }

        return implode("\n", $lines);
    }

    private function extensionCreate(User $actor, string $json): string
    {
        $a = $this->extensionFields($json, true);
        $e = $this->extensions->create($actor, $a);

        return "Registro de extensión {$e->id} creado como borrador.";
    }

    private function extensionUpdate(User $actor, string $id, string $json): string
    {
        $a = $this->extensionFields($json, false);
        $e = $this->extensions->update($actor, ExtensionRecord::query()->findOrFail($this->id($id)), $a);

        return "Registro de extensión {$e->id} actualizado.";
    }

    private function extensionFields(string $json, bool $create): array
    {
        $required = ['extension_type_id', 'title', 'organization_name', 'start_date', 'summary'];
        $data = $this->mutation($json, [...$required, 'participants', 'end_date'], ['extension_type_id' => ($create ? 'required' : 'sometimes|required').'|integer|min:1', 'title' => ($create ? 'required' : 'sometimes|required').'|string|max:180', 'organization_name' => ($create ? 'required' : 'sometimes|required').'|string|max:180', 'participants' => 'sometimes|array|max:15', 'participants.*' => 'string|max:100', 'start_date' => ($create ? 'required' : 'sometimes|required').'|date_format:Y-m-d', 'end_date' => 'nullable|date_format:Y-m-d', 'summary' => ($create ? 'required' : 'sometimes|required').'|string|max:1500'], $create ? $required : []);
        if (! $create && $data === []) {
            throw new EmailRejection('parameters');
        }

        return $data;
    }

    private function extensionTypes(): string
    {
        $lines = ['Tipos de extensión activos (máximo 20):'];
        foreach ($this->extensions->typesForSelection()->take(20) as $t) {
            $lines[] = "{$t->id} | ".$this->text($t->name, 100);
        }

        return implode("\n", $lines);
    }

    private function extensionTypeChange(?string $id, string $json): string
    {
        $a = $this->mutation($json, ['name', 'is_active'], ['name' => 'required|string|max:120', 'is_active' => 'sometimes|boolean'], ['name']);
        $t = $id === null ? $this->extensions->createType($a) : $this->extensions->updateType($this->id($id), $a);

        return "Tipo de extensión {$t->id} guardado.";
    }

    private function productByCode(string $code): AcademicProduct
    {
        if (! preg_match('/\\AAP-[A-Z0-9]{26}\\z/D', $code)) {
            throw new EmailRejection('parameters');
        }

        return AcademicProduct::query()->where('code', $code)->firstOrFail();
    }

    private function userActivation(string $command, string $id): string
    {
        $user = User::query()->findOrFail($this->id($id));
        $active = $command === 'USUARIO_ACTIVAR';
        $this->users->update($user, ['is_active' => $active]);

        return 'Usuario '.$user->id.($active ? ' activado.' : ' desactivado.');
    }

    private function submitProduct(User $actor, string $code): string
    {
        $p = $this->editorial->submit($actor, $this->productByCode($code));

        return "Producto {$p->code} enviado a revisión.";
    }

    private function reviewQueue(): string
    {
        $lines = ['Cola de revisión (máximo 50):'];
        foreach ($this->editorial->reviewQueue(50)->items() as $p) {
            $lines[] = $p->code.' | '.$this->text($p->title, 160);
        }

        return implode("\n", $lines);
    }

    private function reviewProduct(User $actor, string $command, string $code, string $note): string
    {
        if (mb_strlen(trim($note)) < 3 || mb_strlen($note) > 1000) {
            throw new EmailRejection('parameters');
        }
        $p = $this->productByCode($code);
        $p = $command === 'PRODUCTO_OBSERVAR' ? $this->editorial->observe($actor, $p, $note) : $this->editorial->reject($actor, $p, $note);

        return "Producto {$p->code}: {$p->status}.";
    }

    private function publishWorkflow(User $actor, string $command, string $code): string
    {
        $p = $this->productByCode($code);
        $p = $command === 'PRODUCTO_APROBAR' ? $this->editorial->approve($actor, $p) : $this->editorial->publish($actor, $p);

        return "Producto {$p->code}: {$p->status}.";
    }

    private function productHistory(User $actor, string $code): string
    {
        $lines = ['Historial del producto:'];
        foreach ($this->editorial->history($actor, $this->productByCode($code)) as $event) {
            $lines[] = $event['from_status'].' → '.$event['to_status'].' | '.$this->text((string) ($event['note'] ?? ''), 250);
        }

        return implode("\n", $lines);
    }

    private function productFileList(User $actor, string $code): string
    {
        $lines = ['Archivos del producto (máximo 20):'];
        foreach (array_slice($this->productFiles->list($actor, $this->productByCode($code)), 0, 20) as $file) {
            $lines[] = $file['id'].' | '.$this->text($file['original_name'], 120).' | '.$file['size_bytes'].' bytes | '.($file['is_primary'] ? 'principal' : 'secundario').' | '.($file['is_active'] ? 'activo' : 'archivado');
        }

        return implode("\n", $lines);
    }

    private function manageProductFile(User $actor, string $command, string $code, string $fileId): string
    {
        $id = $this->id($fileId);
        $product = $this->productByCode($code);
        $file = $command === 'ARCHIVO_PRINCIPAL' ? $this->productFiles->setPrimary($actor, $product, $id) : $this->productFiles->archive($actor, $product, $id);

        return "Archivo {$file['id']} actualizado.";
    }

    private function uploadProductFile(User $actor, string $code, string $primary, array $attachments, ?callable $journal): string
    {
        if (count($attachments) !== 1 || ! in_array($primary, ['true', 'false'], true) || ! app()->environment(['local', 'testing']) || $journal === null) {
            throw new EmailRejection('attachments');
        }
        $product = $this->productByCode($code);
        $attachment = $attachments[0];
        $bytes = base64_decode($attachment['content_base64'], true);
        if ($bytes === false || strlen($bytes) > config('email_commands.max_attachment_bytes')) {
            throw new EmailRejection('attachments');
        }
        $temporary = tempnam(sys_get_temp_dir(), 'p1-attachment-');
        if ($temporary === false) {
            throw new \RuntimeException('temporary_file');
        }
        try {
            if (file_put_contents($temporary, $bytes, LOCK_EX) !== strlen($bytes)) {
                throw new \RuntimeException('temporary_file');
            }
            $uploaded = new UploadedFile($temporary, $attachment['filename'], $attachment['mime_type'], null, true);
            $metadata = $this->productFiles->upload($actor, $product, $uploaded, $primary === 'true', $journal);
        } finally {
            if (is_file($temporary)) {
                unlink($temporary);
            }
        }

        return 'Archivo guardado: '.$metadata['id'].' | '.$metadata['original_name'].' | '.$metadata['mime_type'].' | '.$metadata['size_bytes'].' bytes | '.($metadata['is_primary'] ? 'principal' : 'secundario').'.';
    }

    private function downloadPending(string $code, ?array &$outboxAttachment): string
    {
        if (! preg_match('/\\AAP-[A-Z0-9]{26}\\z/D', $code)) {
            throw new EmailRejection('parameters');
        }

        $product = AcademicProduct::query()->where('code', $code)->where('status', 'published')->whereNotNull('published_at')->first();
        abort_if($product === null, 404, 'El producto solicitado no está publicado.');
        $file = AcademicProductFile::query()->where('academic_product_id', $product->id)->where('is_active', true)->where('is_primary', true)->first();
        abort_if($file === null, 404, 'No hay archivo principal activo disponible.');
        $outboxAttachment = ['file_id' => $file->id, 'filename' => $file->original_name, 'mime_type' => $file->mime_type,
            'size_bytes' => $file->size_bytes, 'sha256' => $file->sha256];

        return 'Solicitud de descarga registrada para '.$file->original_name.' ('.$file->mime_type.', '.$file->size_bytes.' bytes). El transporte local no adjunta el contenido.';
    }

    private function text(string $text, int $limit): string
    {
        return mb_substr(preg_replace('/[\p{C}]/u', '', strip_tags($text)) ?? '', 0, $limit);
    }
}
