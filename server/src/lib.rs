//! The ERV server: workouts, plans, health logs and their full GPS and heart rate detail, on the
//! shared `homebrew-server` crate.
//!
//! What every app has (accounts, sign-in, tokens, the change feed, drafts, files, jobs, backups,
//! MCP) is the crate's; this crate adds what SCHEMA.md says ERV adds.

// SQL rows are read as tuples beside their query, as in the crate (its SPEC §7).
#![allow(clippy::type_complexity, clippy::too_many_arguments)]

use std::sync::Arc;

use homebrew_server::App;

mod agents;
mod ai;
mod authoring;
pub mod cards;
pub mod catalogs;
pub mod check;
mod coach_requests;
pub mod files;
pub mod import;
pub mod mcp;
pub mod routes;
pub mod schema;
pub mod types;

/// The app description the crate runs.
pub fn app() -> App {
    let mut a = App::new("erv", env!("CARGO_PKG_VERSION"), schema::MIGRATIONS);
    a.records = types::record_types();
    a.routes = Some(Arc::new(|t| {
        routes::register(t);
        files::register(t);
        import::register(t);
        ai::register(t);
        agents::register(t);
        authoring::register(t);
        coach_requests::register(t);
    }));
    a.mcp_tools = mcp::tools();
    a.file_refs = vec![("record_files", "sha256"), ("import_items", "kept_sha256")];
    a.checks = vec![Arc::new(check::detail), Arc::new(check::exercise_index)];
    a.card_url = Some(Arc::new(|_slug, rt, rec| format!("/{}/{}", rt.plural, rec.id)));
    a
}
