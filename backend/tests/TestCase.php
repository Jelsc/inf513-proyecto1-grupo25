<?php

namespace Tests;

use Illuminate\Foundation\Testing\TestCase as BaseTestCase;

abstract class TestCase extends BaseTestCase
{
    public function createApplication()
    {
        $app = parent::createApplication();

        // Runs before RefreshDatabase or any per-test database setup.
        if (! $app->environment('testing')
            || $app['config']->get('database.default') !== 'sqlite'
            || $app['config']->get('database.connections.sqlite.database') !== ':memory:'
            || $app['config']->get('database.connections.sqlite.url')) {
            throw new \RuntimeException('Tests require isolated in-memory SQLite. Refusing database access.');
        }

        // No alternative configured connection can reach a persistent database.
        $sqlite = $app['config']->get('database.connections.sqlite');
        $app['config']->set('database.connections', ['sqlite' => $sqlite]);

        return $app;
    }
}
