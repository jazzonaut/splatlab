// Translate rustc's GNU dlltool flags to the subset understood by NDK r25c's LLVM.
fn main() {
    let mut cmd = std::process::Command::new("llvm-dlltool.exe");
    let mut args = std::env::args_os().skip(1);
    while let Some(arg) = args.next() {
        if arg == "--temp-prefix" || arg == "-f" {
            args.next();
        } else if arg != "--no-leading-underscore" {
            cmd.arg(arg);
        }
    }
    std::process::exit(cmd.status().unwrap().code().unwrap_or(1));
}
