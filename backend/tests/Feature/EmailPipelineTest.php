<?php

namespace Tests\Feature;

use App\Email\CommandParser;
use App\Email\CommandRegistry;
use App\Email\EmailProcessor;
use App\Email\EmailRejection;
use App\Email\JsonIngress;
use App\Email\LocalEnvelopeAuthenticator;
use App\Email\LocalReplyTransport;
use App\Email\OutboxDrainer;
use App\Models\AcademicProduct;
use App\Models\User;
use App\Services\AcademicProductService;
use App\Services\NewsService;
use App\Services\RepositoryMetricsService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Storage;
use Illuminate\Support\Str;
use PHPUnit\Framework\Attributes\DataProvider;
use RuntimeException;
use Symfony\Component\Process\Process;
use Tests\TestCase;

class EmailPipelineTest extends TestCase
{
    use RefreshDatabase;

    protected function setUp(): void
    {
        parent::setUp();
        config(['email_commands.recipient' => 'repository@p1.invalid', 'email_commands.origin_domains' => ['example.invalid'], 'email_commands.trust_keys' => []]);
    }

    private function envelope(string $subject = 'AYUDA[]', array $overrides = []): array
    {
        return array_replace(['from' => 'reader@example.invalid', 'to' => 'repository@p1.invalid',
            'message_id' => '<'.Str::uuid().'@example.invalid>', 'subject' => $subject], $overrides);
    }

    private function ingest(array $envelope, bool $signed = false): array
    {
        return app(EmailProcessor::class)->ingest(json_encode($envelope, JSON_UNESCAPED_UNICODE | JSON_THROW_ON_ERROR), $signed);
    }

    private function sign(array $envelope, string $nonce = ''): array
    {
        $key = str_repeat('k', 40);
        config(['email_commands.trust_keys' => [$envelope['from'] => $key]]);
        $envelope['auth'] = ['timestamp' => now()->timestamp, 'nonce' => $nonce ?: bin2hex(random_bytes(16)), 'signature' => str_repeat('0', 64)];
        $normalized = app(JsonIngress::class)->decode(json_encode($envelope));
        $envelope['auth']['signature'] = hash_hmac('sha256', app(LocalEnvelopeAuthenticator::class)->canonical($normalized), $key);

        return $envelope;
    }

    private function actor(string $role = 'student', string $email = 'reader@example.invalid', bool $active = true): User
    {
        return User::query()->create(['name' => 'Academic user', 'email' => $email, 'password' => Str::random(40), 'role' => $role, 'is_active' => $active]);
    }

    private function product(User $owner, string $title, string $status = 'draft'): AcademicProduct
    {
        $line = DB::table('research_lines')->insertGetId(['name' => 'Line '.Str::uuid(), 'is_active' => true]);
        $area = DB::table('subject_areas')->insertGetId(['name' => 'Area '.Str::uuid(), 'is_active' => true]);
        $product = app(AcademicProductService::class)->create($owner, [
            'title' => $title, 'product_type_id' => DB::table('product_types')->value('id'),
            'research_line_id' => $line, 'subject_area_id' => $area,
            'authors' => ['Autora Académica'], 'career_unit' => 'Economics',
            'production_year' => 2026, 'summary' => 'Estudio académico', 'keywords' => ['economía'],
        ]);
        $product->update(['status' => $status, 'published_at' => $status === 'published' ? now() : null]);

        return $product;
    }

    private function body(array $result): string
    {
        return DB::table('email_outbox')->where('message_id', $result['id'])->value('body');
    }

    private function attachment(string $name = 'study.pdf', string $bytes = "%PDF-1.4\nfixture\n%%EOF", string $mime = 'application/pdf'): array
    {
        return ['filename' => $name, 'mime_type' => $mime, 'content_base64' => base64_encode($bytes)];
    }

    private function fileSubject(string $command, string $code, string ...$parameters): string
    {
        return $command.json_encode([$code, ...$parameters], JSON_THROW_ON_ERROR);
    }

    public function test_parser_accepts_utf8_spacing_and_escaped_quotes(): void
    {
        // Build the escaped JSON independently to avoid PHP literal ambiguity.
        $subject = '  BUSCAR '.json_encode(['Economía y "docencia" \\ archivo', '2'], JSON_UNESCAPED_UNICODE).'  ';
        $this->assertSame(['BUSCAR', ['Economía y "docencia" \\ archivo', '2']], app(CommandParser::class)->parse($subject));
    }

    public static function invalidSubjects(): array
    {
        return [
            ['buscar["x"]'], ['BUSCAR[1]'], ['BUSCAR[null]'], ['BUSCAR[true]'],
            ['BUSCAR[["x"]]'], ['BUSCAR[{"a":"b"}]'], ['BUSCAR["x",]'],
            ['BUSCAR["x"] DROP TABLE users'], ['BUSCAR["x"]\r\nBcc: bad@example.invalid'],
            ['BUSCAR["\\n"]'], ['BUSCAR["\\u0000"]'], ['UNKNOWN[]'], ['LISPER[]'], ['AYUDA['],
            ['AYUDA["1","2","3","4","5"]'], ['BUSCAR["'.str_repeat('x', 513).'"]'],
            [str_repeat('A', 8193)], ['BUSCAR["x"'."\n".']'],
        ];
    }

    #[DataProvider('invalidSubjects')]
    public function test_parser_rejects_invalid_subjects(string $subject): void
    {
        $this->expectException(EmailRejection::class);
        app(CommandParser::class)->parse($subject);
    }

    public function test_public_help_mime_decoding_and_durable_reply(): void
    {
        $subject = '=?UTF-8?B?'.base64_encode('AYUDA[]').'?=';
        $result = $this->ingest($this->envelope($subject));
        $this->assertSame('completed', $result['status']);
        $this->assertStringContainsString('Éxito', $this->body($result));
        $this->assertStringContainsString('AYUDA[]', $this->body($result));
        $this->assertDatabaseCount('email_local_deliveries', 0);
        $this->assertDatabaseHas('email_messages', ['id' => $result['id'], 'actor_id' => null, 'command' => 'AYUDA']);
    }

    public function test_search_and_detail_only_show_published_products(): void
    {
        $owner = $this->actor();
        $published = $this->product($owner, 'Economía pública', 'published');
        $draft = $this->product($owner, 'Confidential draft');
        $this->product($owner, 'Confidential observed', 'observed');
        $search = $this->ingest($this->envelope('BUSCAR[""]'));
        $this->assertStringContainsString('Economía pública', $this->body($search));
        $this->assertStringNotContainsString('Confidential', $this->body($search));
        $keyword = $this->ingest($this->envelope('BUSCAR["economía","1"]'));
        $this->assertStringContainsString($published->code, $this->body($keyword));
        $detail = $this->ingest($this->envelope('DETALLE["'.$published->code.'"]'));
        $this->assertSame('ok', $detail['result_code']);
        $this->assertStringContainsString('Autora Académica', $this->body($detail));
        $this->assertStringNotContainsString('owner_id', $this->body($detail));
        $hidden = $this->ingest($this->envelope('DETALLE["'.$draft->code.'"]'));
        $missing = $this->ingest($this->envelope('DETALLE["AP-'.str_repeat('0', 26).'"]'));
        $this->assertSame('not_found', $hidden['result_code']);
        $this->assertSame('not_found', $missing['result_code']);
    }

    public function test_public_news_reads_are_bounded_and_never_include_drafts(): void
    {
        $news = app(NewsService::class);
        $published = $news->publish($news->create(['title' => 'Convocatoria abierta', 'summary' => 'Información pública', 'body' => str_repeat('texto largo ', 200), 'status' => 'draft']));
        $news->create(['title' => 'Borrador confidencial', 'summary' => 'No publicar', 'body' => 'texto', 'status' => 'draft']);
        $list = $this->ingest($this->envelope('NOTICIAS[]'));
        $search = $this->ingest($this->envelope('BUSCAR_NOTICIAS["Convocatoria"]'));
        $this->assertSame('ok', $list['result_code']);
        $this->assertStringContainsString($published->slug, $this->body($list));
        $this->assertStringNotContainsString('Borrador confidencial', $this->body($list));
        $this->assertStringNotContainsString('texto largo', $this->body($list));
        $this->assertStringContainsString($published->slug, $this->body($search));
    }

    public function test_sql_payload_is_a_bound_search_not_executable_sql(): void
    {
        $this->actor();
        $result = $this->ingest($this->envelope('BUSCAR'.json_encode(["' OR 1=1; DROP TABLE users; --"])));
        $this->assertSame('ok', $result['result_code']);
        $this->assertDatabaseCount('users', 1);
    }

    public function test_spoofed_registered_administrator_cannot_read_private_commands_or_mutate(): void
    {
        $this->actor('administrator');
        foreach (['MISPRODUCTOS[]', 'REPORTE[]'] as $subject) {
            $result = $this->ingest($this->envelope($subject));
            $this->assertSame('forbidden', $result['result_code']);
            $this->assertStringContainsString('Acceso denegado', $this->body($result));
        }
        $mutation = $this->ingest($this->envelope('CREARUSUARIO["attacker@example.invalid","administrator"]'));
        $this->assertSame('unknown_command', $mutation['result_code']);
        $this->assertDatabaseCount('users', 1);
    }

    public function test_signed_academic_roles_can_only_list_their_own_products(): void
    {
        foreach (['student', 'teacher', 'administrator'] as $role) {
            $email = $role.'@example.invalid';
            $actor = $this->actor($role, $email);
            $this->product($actor, 'Private '.$role);
            $result = $this->ingest($this->sign($this->envelope('MISPRODUCTOS[]', ['from' => $email])), true);
            $this->assertSame('ok', $result['result_code']);
            $this->assertStringContainsString('Private '.$role, $this->body($result));
            foreach (array_diff(['student', 'teacher', 'administrator'], [$role]) as $other) {
                $this->assertStringNotContainsString('Private '.$other, $this->body($result));
            }
        }
    }

    public function test_cu1_admin_user_creation_is_role_limited_and_duplicate_message_is_idempotent(): void
    {
        $admin = $this->actor('administrator', 'admin@example.invalid');
        $subject = 'USUARIO_CREAR'.json_encode([json_encode(['name' => 'Docente', 'email' => 'new@example.invalid', 'role' => 'teacher'])]);
        $envelope = $this->sign($this->envelope($subject, ['from' => $admin->email]));
        $result = $this->ingest($envelope, true);
        $this->assertSame('ok', $result['result_code']);
        $this->assertStringNotContainsString('password', $this->body($result));
        $this->assertSame('duplicate', $this->ingest($envelope, true)['status']);
        $this->assertDatabaseCount('users', 2);
        $this->assertDatabaseHas('users', ['email' => 'new@example.invalid', 'role' => 'teacher']);
        $bad = $this->ingest($this->sign($this->envelope('USUARIO_CREAR'.json_encode([json_encode(['name' => 'Admin', 'email' => 'x@example.invalid', 'role' => 'administrator'])]), ['from' => $admin->email])), true);
        $this->assertSame('parameters', $bad['result_code']);
        $this->assertStringContainsString('Comando inválido', $this->body($bad));
    }

    public function test_cu3_product_creation_uses_owner_and_service_generated_code(): void
    {
        $owner = $this->actor('teacher', 'teacher@example.invalid');
        $data = ['title' => 'Nuevo estudio', 'product_type_id' => DB::table('product_types')->value('id'), 'research_line_id' => DB::table('research_lines')->insertGetId(['name' => 'Linea '.Str::uuid(), 'is_active' => true]), 'subject_area_id' => DB::table('subject_areas')->insertGetId(['name' => 'Area '.Str::uuid(), 'is_active' => true]), 'authors' => ['Autora'], 'career_unit' => 'Economía', 'production_year' => 2026, 'summary' => 'Resumen', 'keywords' => ['academia']];
        $subject = 'PRODUCTO_CREAR'.json_encode([json_encode($data, JSON_UNESCAPED_UNICODE)]);
        $result = $this->ingest($this->sign($this->envelope($subject, ['from' => $owner->email])), true);
        $this->assertSame('ok', $result['result_code']);
        $this->assertDatabaseHas('academic_products', ['owner_id' => $owner->id, 'title' => 'Nuevo estudio', 'status' => 'draft']);
        $this->assertStringContainsString('AP-', $this->body($result));
    }

    public function test_json_mutations_reject_unknown_fields_and_public_cu2_never_exposes_draft(): void
    {
        $admin = $this->actor('administrator', 'admin@example.invalid');
        $unknown = ['title' => 'Borrador', 'body' => 'Contenido', 'status' => 'published'];
        $result = $this->ingest($this->sign($this->envelope('NOTICIA_CREAR'.json_encode([json_encode($unknown)]), ['from' => $admin->email])), true);
        $this->assertSame('parameters', $result['result_code']);
        $this->assertDatabaseCount('news', 0);
        $draft = app(NewsService::class)->create(['title' => 'Secreto editorial', 'summary' => 'privado', 'body' => 'contenido', 'status' => 'draft']);
        $public = $this->ingest($this->envelope('NOTICIA_DETALLE'.json_encode([$draft->slug])));
        $this->assertSame('not_found', $public['result_code']);
        $this->assertStringContainsString('No se encontró', $this->body($public));
    }

    public function test_cu1_and_cu2_admin_commands_deny_non_admin_and_keep_spanish_error(): void
    {
        $teacher = $this->actor('teacher', 'teacher@example.invalid');
        foreach (['USUARIOS_LISTAR[]', 'NOTICIAS_BORRADORES[]', 'NOTICIA_CREAR'.json_encode([json_encode(['title' => 'x', 'body' => 'y'])])] as $subject) {
            $result = $this->ingest($this->sign($this->envelope($subject, ['from' => $teacher->email])), true);
            $this->assertSame('forbidden', $result['result_code']);
            $this->assertStringContainsString('Acceso denegado', $this->body($result));
        }
    }

    public function test_cu4_project_and_extension_commands_enforce_owner_scope(): void
    {
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $lineId = DB::table('research_lines')->insertGetId(['name' => 'Research '.Str::uuid(), 'is_active' => true]);
        $projectData = ['research_line_id' => $lineId, 'title' => 'Owned project', 'researchers' => [['name' => 'Researcher']], 'start_date' => '2026-01-01', 'summary' => 'Private summary'];
        $projectResult = $this->ingest($this->sign($this->envelope('PROYECTO_CREAR'.json_encode([json_encode($projectData)]), ['from' => $owner->email])), true);
        $this->assertSame('ok', $projectResult['result_code']);
        $projectId = DB::table('research_projects')->value('id');
        $typeId = DB::table('extension_types')->value('id');
        $extensionData = ['extension_type_id' => $typeId, 'title' => 'Owned extension', 'organization_name' => 'Organization', 'start_date' => '2026-02-01', 'summary' => 'Private activity'];
        $extensionResult = $this->ingest($this->sign($this->envelope('EXTENSION_CREAR'.json_encode([json_encode($extensionData)]), ['from' => $owner->email])), true);
        $this->assertSame('ok', $extensionResult['result_code']);
        $extensionId = DB::table('extension_records')->value('id');

        $other = $this->actor('student', 'other@example.invalid');
        $projectList = $this->ingest($this->sign($this->envelope('MIS_PROYECTOS[]', ['from' => $other->email]), bin2hex(random_bytes(16))), true);
        $extensionList = $this->ingest($this->sign($this->envelope('MIS_EXTENSIONES[]', ['from' => $other->email]), bin2hex(random_bytes(16))), true);
        $this->assertStringNotContainsString('Owned project', $this->body($projectList));
        $this->assertStringNotContainsString('Owned extension', $this->body($extensionList));
        $projectUpdate = $this->ingest($this->sign($this->envelope('PROYECTO_ACTUALIZAR'.json_encode([(string) $projectId, json_encode(['title' => 'Hijacked'])]), ['from' => $other->email]), bin2hex(random_bytes(16))), true);
        $extensionUpdate = $this->ingest($this->sign($this->envelope('EXTENSION_ACTUALIZAR'.json_encode([(string) $extensionId, json_encode(['title' => 'Hijacked'])]), ['from' => $other->email]), bin2hex(random_bytes(16))), true);
        $this->assertSame('forbidden', $projectUpdate['result_code']);
        $this->assertSame('forbidden', $extensionUpdate['result_code']);
        $this->assertStringContainsString('Acceso denegado', $this->body($projectUpdate));
        $this->assertDatabaseHas('research_projects', ['id' => $projectId, 'title' => 'Owned project']);
        $this->assertDatabaseHas('extension_records', ['id' => $extensionId, 'title' => 'Owned extension']);
    }

    public function test_only_signed_active_administrator_can_read_summary_report(): void
    {
        $this->actor('teacher');
        $denied = $this->ingest($this->sign($this->envelope('REPORTE[]')), true);
        $this->assertSame('forbidden', $denied['result_code']);
        $admin = $this->actor('administrator', 'admin@example.invalid');
        $this->product($admin, 'Draft report item');
        $result = $this->ingest($this->sign($this->envelope('REPORTE[]', ['from' => $admin->email])), true);
        $this->assertSame('ok', $result['result_code']);
        $this->assertStringContainsString('Productos: 1', $this->body($result));
    }

    public function test_cu8_detailed_reports_are_admin_only_bounded_and_exclude_sensitive_fields(): void
    {
        $owner = $this->actor('teacher', 'teacher@example.invalid');
        $product = $this->product($owner, 'Report product', 'published');
        app(RepositoryMetricsService::class)->recordProductView($product->code, (string) Str::uuid());
        app(RepositoryMetricsService::class)->recordProductDownload($product->code, (string) Str::uuid());
        app(RepositoryMetricsService::class)->recordLoginAttempt(false, null, '192.0.2.44');
        foreach (['teacher', 'student'] as $role) {
            $actor = $role === 'teacher' ? $owner : $this->actor($role, 'student@example.invalid');
            foreach (['REPORTE_NEGOCIO[]', 'REPORTE_ACCESO[]'] as $subject) {
                $denied = $this->ingest($this->sign($this->envelope($subject, ['from' => $actor->email]), bin2hex(random_bytes(16))), true);
                $this->assertSame('forbidden', $denied['result_code']);
            }
        }
        $admin = $this->actor('administrator', 'admin@example.invalid');
        foreach (['REPORTE_NEGOCIO[]' => ['Reporte de negocio', 'Productos: 1'], 'REPORTE_ACCESO[]' => ['Reporte de acceso', 'Inicios fallidos: 1']] as $subject => $expected) {
            $envelope = $this->sign($this->envelope($subject, ['from' => $admin->email]));
            $result = $this->ingest($envelope, true);
            $body = $this->body($result);
            $this->assertSame('ok', $result['result_code']);
            foreach ($expected as $text) {
                $this->assertStringContainsString($text, $body);
            }
            $this->assertLessThanOrEqual(20000, strlen($body));
            $this->assertStringNotContainsString('192.0.2.44', $body);
            $this->assertStringNotContainsString('source_ip', $body);
            $this->assertSame('duplicate', $this->ingest($envelope, true)['status']);
        }
    }

    public function test_authentication_rejects_wrong_key_expiry_future_body_tampering_and_identity_binding(): void
    {
        $this->actor('administrator');
        $signed = $this->sign($this->envelope('REPORTE[]'));
        $wrong = $signed;
        $wrong['auth']['signature'] = str_repeat('0', 64);
        $expired = $signed;
        $expired['auth']['timestamp'] -= 301;
        $future = $signed;
        $future['auth']['timestamp'] += 301;
        $body = $signed;
        $body['body'] = 'tampered';
        $sender = $signed;
        $sender['from'] = 'someone@example.invalid';
        foreach ([$wrong, $expired, $future, $body, $sender] as $envelope) {
            $this->assertSame('rejected', $this->ingest($envelope, true)['status']);
        }
        // Expiry must also fail with a correct signature (not just because timestamp changed).
        $this->travel(301)->seconds();
        $this->assertSame('rejected', $this->ingest($signed, true)['status']);
        $this->travelBack();
        $this->assertSame('rejected', $this->ingest($signed, false)['status']);
        $this->assertDatabaseCount('email_outbox', 0);
    }

    public function test_inactive_missing_users_and_production_signed_mode_fail_without_disclosure(): void
    {
        $this->actor('administrator', active: false);
        $inactive = $this->ingest($this->sign($this->envelope('REPORTE[]')), true);
        $missing = $this->ingest($this->sign($this->envelope('REPORTE[]', ['from' => 'missing@example.invalid'])), true);
        $this->assertSame('rejected', $inactive['result_code']);
        $this->assertSame('rejected', $missing['result_code']);
        $this->app['env'] = 'production';
        $this->assertSame('rejected', $this->ingest($this->sign($this->envelope()), true)['status']);
        $this->artisan('p1:email-outbox', ['--show-body' => true])->assertExitCode(1);
        $this->artisan('p1:email-drain')->assertExitCode(1);
    }

    public function test_nonce_reuse_new_message_is_rejected_but_exact_duplicate_is_idempotent(): void
    {
        $this->actor();
        $first = $this->sign($this->envelope('MISPRODUCTOS[]'));
        $result = $this->ingest($first, true);
        $duplicate = $this->ingest($first, true);
        $this->assertSame('duplicate', $duplicate['status']);
        $this->assertSame($result['id'], $duplicate['id']);
        $replay = $this->sign($this->envelope('MISPRODUCTOS[]'), $first['auth']['nonce']);
        $this->assertSame('rejected', $this->ingest($replay, true)['status']);
        $this->assertDatabaseCount('email_messages', 1);
        $this->assertDatabaseCount('email_outbox', 1);
    }

    public function test_same_message_id_is_not_reprocessed_and_conflicting_payload_is_rejected(): void
    {
        $envelope = $this->envelope();
        $result = $this->ingest($envelope);
        $this->assertSame('duplicate', $this->ingest($envelope)['status']);
        $envelope['subject'] = 'BUSCAR[""]';
        $this->assertSame('rejected', $this->ingest($envelope)['status']);
        $this->assertDatabaseCount('email_messages', 1);
        app(OutboxDrainer::class)->drain();
        app(OutboxDrainer::class)->drain();
        $this->assertDatabaseHas('email_outbox', ['message_id' => $result['id'], 'attempts' => 1, 'status' => 'delivered']);
        $this->assertDatabaseCount('email_local_deliveries', 1);
    }

    public function test_failed_delivery_retries_without_executing_command_again(): void
    {
        $this->mock(CommandRegistry::class)->shouldReceive('execute')->once()->andReturn('Ayuda local.');
        $envelope = $this->envelope();
        $result = $this->ingest($envelope);
        $transport = $this->mock(LocalReplyTransport::class);
        $transport->shouldReceive('deliver')->once()->andThrow(new RuntimeException('secret SQL password=/internal/path'));
        $this->assertSame(1, app(OutboxDrainer::class)->drain());
        $this->assertDatabaseHas('email_outbox', ['message_id' => $result['id'], 'attempts' => 1, 'status' => 'pending']);
        $this->assertSame(0, app(OutboxDrainer::class)->drain());
        $this->travel(61)->seconds();
        $this->app->instance(LocalReplyTransport::class, new LocalReplyTransport);
        $this->assertSame(1, app(OutboxDrainer::class)->drain());
        $this->assertSame('duplicate', $this->ingest($envelope)['status']);
        $this->assertDatabaseCount('email_messages', 1);
        $this->assertDatabaseCount('email_local_deliveries', 1);
        $this->assertStringNotContainsString('secret SQL', json_encode(DB::table('email_audit_events')->get()));
    }

    public function test_five_failed_attempts_are_dead_and_never_automatically_requeued(): void
    {
        $result = $this->ingest($this->envelope());
        $this->mock(LocalReplyTransport::class)->shouldReceive('deliver')->times(5)->andThrow(new RuntimeException('failure'));
        for ($i = 0; $i < 5; $i++) {
            $this->assertSame(1, app(OutboxDrainer::class)->drain());
            $this->travel(2)->hours();
        }
        $this->assertSame(0, app(OutboxDrainer::class)->drain());
        $this->assertDatabaseHas('email_outbox', ['message_id' => $result['id'], 'attempts' => 5, 'status' => 'dead']);
    }

    public function test_business_exception_rolls_back_work_and_returns_only_safe_spanish_error(): void
    {
        $this->mock(CommandRegistry::class)->shouldReceive('execute')->once()->andReturnUsing(function () {
            DB::table('research_lines')->insert(['name' => 'Must roll back', 'is_active' => true]);
            throw new RuntimeException('password=secret /internal/path SELECT * FROM users');
        });
        $result = $this->ingest($this->envelope('BUSCAR["sensitive credential-like text"]', ['body' => 'secret body']));
        $this->assertSame('internal_error', $result['result_code']);
        $this->assertDatabaseMissing('research_lines', ['name' => 'Must roll back']);
        $this->assertStringContainsString('No se pudo procesar', $this->body($result));
        $persisted = json_encode([DB::table('email_messages')->get(), DB::table('email_audit_events')->get(), DB::table('email_outbox')->get()]);
        foreach (['password=', 'secret body', '/internal/path', 'SELECT *', 'credential-like'] as $sensitive) {
            $this->assertStringNotContainsString($sensitive, $persisted);
        }
        $this->assertDatabaseHas('email_audit_events', ['event' => 'internal_error', 'diagnostic' => RuntimeException::class.':0']);
    }

    public static function unsafeEnvelopes(): array
    {
        return [
            [['from' => "reader@example.invalid\r\nBcc: x@example.invalid"]],
            [['from' => 'Display Name <reader@example.invalid>']], [['from' => 'reader@external.invalid']],
            [['from' => 'repository@p1.invalid']], [['from' => 'no-reply@example.invalid']],
            [['auto_submitted' => 'auto-replied']], [['precedence' => 'bulk']], [['precedence' => 'list']],
            [['reply_to' => 'other@example.invalid']], [['return_path' => '<>']],
            [['message_id' => 'invalid']], [['to' => 'other@p1.invalid']],
            [['attachments' => [['path' => '/etc/passwd']]]], [['attachments' => null]],
            [['body' => null]], [['body' => ['unexpected']]], [['subject' => null]],
            [['subject' => str_repeat('x', 8193)]], [['body' => str_repeat('x', 32769)]],
            [['unexpected_header' => 'x']],
        ];
    }

    #[DataProvider('unsafeEnvelopes')]
    public function test_unsafe_origins_headers_loops_types_and_size_never_get_a_reply(array $overrides): void
    {
        $this->assertSame('rejected', $this->ingest($this->envelope(overrides: $overrides))['status']);
        $this->assertDatabaseCount('email_messages', 0);
        $this->assertDatabaseCount('email_outbox', 0);
        $this->assertDatabaseCount('email_audit_events', 1);
    }

    public function test_mime_header_cannot_smuggle_newlines(): void
    {
        $result = $this->ingest($this->envelope('=?UTF-8?B?'.base64_encode("AYUDA[]\r\nBcc: x@example.invalid").'?='));
        $this->assertSame('error', $result['status']);
        $this->assertSame('syntax', $result['result_code']);
    }

    public function test_strict_command_parameter_semantics(): void
    {
        foreach (['AYUDA["extra"]', 'BUSCAR[]', 'BUSCAR["x","0"]', 'BUSCAR["x","1000"]', 'DETALLE["../../etc/passwd"]', 'MISPRODUCTOS["extra"]'] as $subject) {
            $result = $this->ingest($this->envelope($subject));
            $this->assertSame('parameters', $result['result_code']);
        }
    }

    public function test_sender_rate_and_queue_capacity_are_bounded_without_extra_replies(): void
    {
        config(['email_commands.sender_hour_limit' => 1]);
        $first = $this->envelope();
        $this->assertSame('completed', $this->ingest($first)['status']);
        $this->assertSame('duplicate', $this->ingest($first)['status']);
        $this->assertSame('rejected', $this->ingest($this->envelope())['status']);
        config(['email_commands.max_pending' => 1]);
        $this->assertSame('rejected', $this->ingest($this->envelope(overrides: ['from' => 'other@example.invalid']))['status']);
        $this->assertDatabaseCount('email_outbox', 1);
    }

    public function test_local_outbox_inspection_and_drain_commands(): void
    {
        $this->ingest($this->envelope());
        $this->artisan('p1:email-outbox', ['--show-body' => true])->expectsOutputToContain('AYUDA[]')->assertSuccessful();
        $this->artisan('p1:email-outbox', ['--audit' => true])->expectsOutputToContain('correlation_id')->assertSuccessful();
        $this->artisan('p1:email-drain', ['--limit' => '1'])->expectsOutputToContain('Respuestas procesadas: 1')->assertSuccessful();
        $this->artisan('p1:email-drain', ['--limit' => '101'])->assertExitCode(1);
    }

    public function test_q_encoded_utf8_search_subject_is_decoded_without_changing_parameter_text(): void
    {
        $owner = $this->actor();
        $this->product($owner, 'Economía pública', 'published');
        $result = $this->ingest($this->envelope('=?UTF-8?Q?BUSCAR["econom=C3=ADa"]?='));
        $this->assertSame('ok', $result['result_code']);
        $this->assertStringContainsString('Economía pública', $this->body($result));
    }

    public function test_malformed_json_and_invalid_utf8_are_rejected_without_reply(): void
    {
        foreach (['{', '[]', '{}', "\xff", '{"from":null}', str_repeat(' ', 32769)] as $json) {
            $this->assertSame('rejected', app(EmailProcessor::class)->ingest($json)['status']);
        }
        $this->assertDatabaseCount('email_outbox', 0);
    }

    public function test_signature_covers_subject_recipient_and_message_id(): void
    {
        $this->actor('administrator');
        $signed = $this->sign($this->envelope('AYUDA[]'));
        foreach (['subject' => 'REPORTE[]', 'message_id' => '<changed@example.invalid>'] as $field => $value) {
            $changed = $signed;
            $changed[$field] = $value;
            $this->assertSame('rejected', $this->ingest($changed, true)['status']);
        }
        config(['email_commands.recipient' => 'other@p1.invalid']);
        $signed['to'] = 'other@p1.invalid';
        $this->assertSame('rejected', $this->ingest($signed, true)['status']);
        $this->assertDatabaseCount('email_outbox', 0);
    }

    public function test_untrusted_sender_gets_the_same_denial_whether_an_account_exists_or_not(): void
    {
        $this->actor('administrator');
        $registered = $this->ingest($this->envelope('REPORTE[]'));
        $unknown = $this->ingest($this->envelope('REPORTE[]', ['from' => 'unknown@example.invalid']));
        $this->assertSame('forbidden', $registered['result_code']);
        $this->assertSame($registered['result_code'], $unknown['result_code']);
        $this->assertSame(explode("\n", $this->body($registered))[2], explode("\n", $this->body($unknown))[2]);
    }

    public function test_local_signer_refuses_production_before_reading_input(): void
    {
        $this->app['env'] = 'production';
        $this->artisan('p1:email-sign-local')->assertExitCode(1);
    }

    public function test_local_signer_cli_produces_a_verifiable_envelope_without_printing_its_key(): void
    {
        $this->actor();
        $key = str_repeat('test-only-', 5);
        config(['email_commands.trust_keys' => ['reader@example.invalid' => $key]]);
        $process = new Process([PHP_BINARY, 'artisan', 'p1:email-sign-local'], base_path(), [
            'APP_ENV' => 'testing', 'DB_CONNECTION' => 'sqlite', 'DB_DATABASE' => ':memory:', 'DB_URL' => '',
            'P1_EMAIL_RECIPIENT' => 'repository@p1.invalid', 'P1_EMAIL_ORIGIN_DOMAINS' => 'example.invalid',
            'P1_EMAIL_TRUST_KEYS' => json_encode(['reader@example.invalid' => $key]),
        ]);
        $process->setInput(json_encode($this->envelope('MISPRODUCTOS[]')));
        $process->run();
        $this->assertSame(0, $process->getExitCode(), 'Local signing command failed.');
        $this->assertStringNotContainsString($key, $process->getOutput().$process->getErrorOutput());
        $result = app(EmailProcessor::class)->ingest(trim($process->getOutput()), true);
        $this->assertSame('ok', $result['result_code']);
        $this->assertStringContainsString('Mis productos', $this->body($result));
    }

    public function test_cu1_admin_activation_and_deactivation_are_signed_and_role_limited(): void
    {
        $admin = $this->actor('administrator', 'admin@example.invalid');
        $target = $this->actor('student', 'target@example.invalid', false);
        $activate = $this->ingest($this->sign($this->envelope('USUARIO_ACTIVAR["'.$target->id.'"]', ['from' => $admin->email])), true);
        $this->assertSame('ok', $activate['result_code']);
        $this->assertDatabaseHas('users', ['id' => $target->id, 'is_active' => true]);
        $deactivate = $this->ingest($this->sign($this->envelope('USUARIO_DESACTIVAR["'.$target->id.'"]', ['from' => $admin->email]), bin2hex(random_bytes(16))), true);
        $this->assertSame('ok', $deactivate['result_code']);
        $this->assertDatabaseHas('users', ['id' => $target->id, 'is_active' => false]);
        $teacher = $this->actor('teacher', 'teacher@example.invalid');
        $denied = $this->ingest($this->sign($this->envelope('USUARIO_ACTIVAR["'.$target->id.'"]', ['from' => $teacher->email])), true);
        $this->assertSame('forbidden', $denied['result_code']);
    }

    public function test_cu5_owner_can_submit_and_admin_can_observe_with_validated_note(): void
    {
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $product = $this->product($owner, 'Workflow test');
        $submitted = $this->ingest($this->sign($this->envelope('PRODUCTO_ENVIAR_REVISION["'.$product->code.'"]', ['from' => $owner->email])), true);
        $this->assertSame('ok', $submitted['result_code']);
        $this->assertDatabaseHas('academic_products', ['id' => $product->id, 'status' => 'in_review']);
        $admin = $this->actor('administrator', 'admin@example.invalid');
        $observed = $this->ingest($this->sign($this->envelope('PRODUCTO_OBSERVAR'.json_encode([$product->code, 'Ajustar resumen']), ['from' => $admin->email])), true);
        $this->assertSame('ok', $observed['result_code']);
        $this->assertDatabaseHas('academic_products', ['id' => $product->id, 'status' => 'observed']);
        $invalid = $this->ingest($this->sign($this->envelope('PRODUCTO_RECHAZAR'.json_encode([$product->code, '  ']), ['from' => $admin->email]), bin2hex(random_bytes(16))), true);
        $this->assertSame('parameters', $invalid['result_code']);
    }

    public function test_cu5_upload_metadata_and_cu7_outbox_relation_keep_storage_private(): void
    {
        Storage::fake('academic_private');
        config(['academic.files.disk' => 'academic_private']);
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $product = $this->product($owner, 'File product');
        $subject = $this->fileSubject('ARCHIVO_SUBIR', $product->code, 'true');
        $upload = $this->ingest($this->sign($this->envelope($subject, ['from' => $owner->email, 'attachments' => [$this->attachment()]])), true);
        $this->assertSame('ok', $upload['result_code']);
        $this->assertStringContainsString('study.pdf', $this->body($upload));
        $this->assertStringNotContainsString('email-imports', $this->body($upload));
        $file = DB::table('academic_product_files')->first();
        $this->assertStringStartsWith('email-imports/', $file->path);
        $this->assertDatabaseHas('academic_product_files', ['id' => $file->id, 'is_primary' => true]);
        $list = $this->ingest($this->sign($this->envelope('ARCHIVOS_PRODUCTO["'.$product->code.'"]', ['from' => $owner->email]), bin2hex(random_bytes(16))), true);
        $this->assertStringContainsString('study.pdf', $this->body($list));
        $this->assertStringNotContainsString($file->path, $this->body($list));

        $product->update(['status' => 'published', 'published_at' => now()]);
        $download = $this->ingest($this->envelope('ARCHIVO_DESCARGAR["'.$product->code.'"]'));
        $this->assertSame('ok', $download['result_code']);
        $this->assertDatabaseHas('email_outbox_attachments', ['academic_product_file_id' => $file->id, 'filename' => 'study.pdf', 'mime_type' => 'application/pdf']);
        $this->artisan('p1:email-outbox', ['--show-body' => true])->expectsOutputToContain('attachment_filename')->assertSuccessful();
        $this->assertStringNotContainsString($file->path, $this->body($download));
        $this->assertStringNotContainsString('email-imports/', $this->body($download));
    }

    public function test_upload_requires_signed_owner_and_denies_other_owner_and_noneditable_products(): void
    {
        Storage::fake('academic_private');
        config(['academic.files.disk' => 'academic_private']);
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $other = $this->actor('student', 'other@example.invalid');
        $product = $this->product($owner, 'Protected file product');
        $subject = $this->fileSubject('ARCHIVO_SUBIR', $product->code, 'false');
        $this->assertSame('rejected', $this->ingest($this->envelope($subject, ['attachments' => [$this->attachment()]]))['result_code']);
        $denied = $this->ingest($this->sign($this->envelope($subject, ['from' => $other->email, 'attachments' => [$this->attachment()]])), true);
        $this->assertSame('forbidden', $denied['result_code']);
        $product->update(['status' => 'archived']);
        $locked = $this->ingest($this->sign($this->envelope($subject, ['from' => $owner->email, 'attachments' => [$this->attachment()]])), true);
        $this->assertSame('internal_error', $locked['result_code']);
        $this->assertDatabaseCount('academic_product_files', 0);
        $this->assertSame([], Storage::disk('academic_private')->allFiles());
    }

    public function test_signed_administrator_can_upload_for_another_owner(): void
    {
        Storage::fake('academic_private');
        config(['academic.files.disk' => 'academic_private']);
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $admin = $this->actor('administrator', 'admin@example.invalid');
        $product = $this->product($owner, 'Admin-managed file product');
        $subject = $this->fileSubject('ARCHIVO_SUBIR', $product->code, 'false');
        $result = $this->ingest($this->sign($this->envelope($subject, ['from' => $admin->email, 'attachments' => [$this->attachment()]])), true);
        $this->assertSame('ok', $result['result_code']);
        $this->assertDatabaseHas('academic_product_files', ['academic_product_id' => $product->id, 'uploaded_by_id' => $admin->id]);
    }

    public function test_cu7_denies_unpublished_archived_and_secondary_only_documents(): void
    {
        $owner = $this->actor();
        $cases = [
            [$this->product($owner, 'Private download', 'draft'), true, true],
            [$this->product($owner, 'Archived download', 'archived'), true, true],
            [$this->product($owner, 'Archived file download', 'published'), false, false],
            [$this->product($owner, 'Secondary only download', 'published'), true, false],
        ];
        foreach ($cases as [$product, $active, $primary]) {
            DB::table('academic_product_files')->insert(['academic_product_id' => $product->id, 'uploaded_by_id' => $owner->id,
                'disk' => 'academic_private', 'path' => 'products/'.$product->id.'/'.Str::uuid().'.pdf', 'original_name' => 'private.pdf',
                'mime_type' => 'application/pdf', 'extension' => 'pdf', 'size_bytes' => 12, 'sha256' => str_repeat('a', 64),
                'version' => 1, 'is_primary' => $primary, 'is_active' => $active, 'created_at' => now(), 'updated_at' => now()]);
            $result = $this->ingest($this->envelope('ARCHIVO_DESCARGAR["'.$product->code.'"]'));
            $this->assertSame('not_found', $result['result_code']);
        }
        $this->assertDatabaseCount('email_outbox_attachments', 0);
    }

    public function test_invalid_fixture_attachments_never_create_private_files(): void
    {
        Storage::fake('academic_private');
        config(['academic.files.disk' => 'academic_private']);
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $product = $this->product($owner, 'Rejected fixture product');
        $subject = $this->fileSubject('ARCHIVO_SUBIR', $product->code, 'true');
        $invalid = [
            ['filename' => '../escape.pdf', 'mime_type' => 'application/pdf', 'content_base64' => base64_encode('%PDF-1.4')],
            ['filename' => 'wrong.doc', 'mime_type' => 'application/pdf', 'content_base64' => base64_encode('%PDF-1.4')],
            ['filename' => 'bad.pdf', 'mime_type' => 'application/pdf', 'content_base64' => '%%%'],
            ['filename' => 'empty.pdf', 'mime_type' => 'application/pdf', 'content_base64' => ''],
        ];
        foreach ($invalid as $attachment) {
            $envelope = $this->envelope($subject, ['from' => $owner->email, 'attachments' => [$attachment],
                'auth' => ['timestamp' => now()->timestamp, 'nonce' => bin2hex(random_bytes(16)), 'signature' => str_repeat('0', 64)]]);
            $result = app(EmailProcessor::class)->ingest(json_encode($envelope, JSON_THROW_ON_ERROR), true);
            $this->assertSame('rejected', $result['status']);
        }
        $this->assertSame([], Storage::disk('academic_private')->allFiles());
        $this->assertDatabaseCount('academic_product_files', 0);
    }

    public function test_signed_attachment_bytes_name_and_mime_are_hmac_bound_and_duplicates_do_not_write(): void
    {
        Storage::fake('academic_private');
        config(['academic.files.disk' => 'academic_private']);
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $product = $this->product($owner, 'Signed attachment product');
        $subject = $this->fileSubject('ARCHIVO_SUBIR', $product->code, 'true');
        $signed = $this->sign($this->envelope($subject, ['from' => $owner->email, 'attachments' => [$this->attachment()]]));
        foreach ([['content_base64' => base64_encode('%PDF-1.4 changed')], ['filename' => 'changed.pdf'], ['mime_type' => 'application/msword']] as $change) {
            $tampered = $signed;
            $tampered['attachments'][0] = array_replace($tampered['attachments'][0], $change);
            $this->assertSame('rejected', $this->ingest($tampered, true)['status']);
        }
        $this->assertSame('ok', $this->ingest($signed, true)['result_code']);
        $this->assertSame('duplicate', $this->ingest($signed, true)['status']);
        $this->assertCount(1, Storage::disk('academic_private')->allFiles());
    }

    public function test_failure_after_private_store_removes_the_exact_journaled_file(): void
    {
        Storage::fake('academic_private');
        config(['academic.files.disk' => 'academic_private']);
        Storage::disk('academic_private')->put('products/keep.pdf', '%PDF-1.4 keep');
        $owner = $this->actor('teacher', 'owner@example.invalid');
        $product = $this->product($owner, 'Compensation product');
        DB::unprepared("CREATE TRIGGER fail_email_outbox_insert BEFORE INSERT ON email_outbox BEGIN SELECT RAISE(FAIL, 'test failure'); END");
        $subject = $this->fileSubject('ARCHIVO_SUBIR', $product->code, 'true');
        $result = $this->ingest($this->sign($this->envelope($subject, ['from' => $owner->email, 'attachments' => [$this->attachment()]])), true);
        DB::unprepared('DROP TRIGGER fail_email_outbox_insert');
        $this->assertSame('unavailable', $result['result_code']);
        $this->assertSame(['products/keep.pdf'], Storage::disk('academic_private')->allFiles());
        $this->assertDatabaseCount('academic_product_files', 0);
    }

    public function test_attachment_reconciler_removes_only_old_unreferenced_email_imports(): void
    {
        Storage::fake('academic_private');
        config(['academic.files.disk' => 'academic_private']);
        $disk = Storage::disk('academic_private');
        $oldOrphan = 'email-imports/'.Str::uuid().'/'.Str::uuid().'.pdf';
        $recent = 'email-imports/'.Str::uuid().'/'.Str::uuid().'.pdf';
        $oldReferenced = 'email-imports/'.Str::uuid().'/'.Str::uuid().'.pdf';
        $unrelated = 'products/1/private.pdf';
        $disk->put($oldOrphan, '%PDF-1.4 old');
        $disk->put($recent, '%PDF-1.4 recent');
        $disk->put($oldReferenced, '%PDF-1.4 referenced');
        $disk->put($unrelated, '%PDF-1.4 keep');
        touch($disk->path($oldOrphan), now()->subHours(25)->timestamp);
        touch($disk->path($oldReferenced), now()->subHours(25)->timestamp);
        $owner = $this->actor();
        $product = $this->product($owner, 'Referenced recovery file');
        DB::table('academic_product_files')->insert(['academic_product_id' => $product->id, 'uploaded_by_id' => $owner->id,
            'disk' => 'academic_private', 'path' => $oldReferenced, 'original_name' => 'referenced.pdf', 'mime_type' => 'application/pdf',
            'extension' => 'pdf', 'size_bytes' => 12, 'sha256' => hash('sha256', '%PDF-1.4 recent'), 'version' => 1,
            'is_primary' => true, 'is_active' => true, 'created_at' => now(), 'updated_at' => now()]);
        $this->artisan('p1:email-reconcile-attachments')->assertSuccessful();
        $this->assertFalse($disk->exists($oldOrphan));
        $this->assertTrue($disk->exists($recent));
        $this->assertTrue($disk->exists($oldReferenced));
        $this->assertTrue($disk->exists($unrelated));
    }
}
