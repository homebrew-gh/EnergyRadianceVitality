#[tokio::main]
async fn main() {
    std::process::exit(homebrew_server::cli::main(erv::app, vec![("import", erv::import::command())]).await);
}
