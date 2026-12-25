#include <windows.h>

static wchar_t *skip_program(wchar_t *line) {
    int quoted = 0;
    for (; *line && (quoted || (*line != L' ' && *line != L'\t')); line++)
        if (*line == L'"') quoted = !quoted;
    while (*line == L' ' || *line == L'\t') line++;
    return line;
}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE previous, wchar_t *arguments, int show) {
    (void)instance, (void)previous, (void)arguments, (void)show;
    STARTUPINFOW startup = {.cb = sizeof startup};
    PROCESS_INFORMATION game;
    wchar_t *command = skip_program(GetCommandLineW());
    if (!*command) return ERROR_BAD_ARGUMENTS;
    if (!CreateProcessW(NULL, command, NULL, NULL, FALSE, 0, NULL, NULL, &startup, &game)) return GetLastError();
    CloseHandle(game.hThread);
    WaitForSingleObject(game.hProcess, INFINITE);
    DWORD code = 0;
    GetExitCodeProcess(game.hProcess, &code);
    CloseHandle(game.hProcess);
    return code;
}
