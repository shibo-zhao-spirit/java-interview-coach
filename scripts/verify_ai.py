"""在虚拟机本机通过工作台 API 验收一个五题轮次。仅使用 Python 标准库。"""
import argparse
import getpass
import http.client
import json
import re
import time
import uuid


def check(ok, message):
    if not ok:
        raise SystemExit(message)


class Workspace:
    def __init__(self):
        self.cookie = ""

    def request(self, path, data=None):
        conn = http.client.HTTPConnection("127.0.0.1", 5173, timeout=110)
        try:
            headers = {"Cookie": self.cookie} if self.cookie else {}
            body = None
            if data is not None:
                body = json.dumps(data, ensure_ascii=False).encode("utf-8")
                headers.update({"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())})
            conn.request("GET" if data is None else "POST", "/api/v1/" + path, body, headers)
            response = conn.getresponse()
            raw = response.read().decode("utf-8")
            check(200 <= response.status < 300,
                  f"{path} 返回 HTTP {response.status}，请检查登录、轮次和限额。未重试。")
            if path in ("auth/register", "auth/login"):
                self.cookie = response.getheader("Set-Cookie", "").split(";", 1)[0]
                check(self.cookie.startswith("coach_session="), "未取得登录会话。")
            if path.endswith("/answers"):
                check("event: done" in raw, "答题流中断，请在工作台恢复。未重发答案。")
                return
            return json.loads(raw) if raw else None
        finally:
            conn.close()


def verify_result(q, mode):
    result = q["result"]
    check(result["mock"] == (mode == "mock"), "实际评分模式与期望不符。")
    if mode == "budget":
        check(result["scoreStatus"] == "DEGRADED" and result["totalScore"] is None
              and result["degradedCode"] == "AI_BUDGET_EXCEEDED" and result["referenceAnswer"]
              and not q["followups"], "未按预算不足降级。")
        print("预算不足，未评分，已返回参考答案。")
        return
    check(result["scoreStatus"] == "SCORED", f"本题未评分，原因 {result['degradedCode']}。请查 /config。")
    check(result["totalScore"] is not None and result["maxScore"] > 0, "本题没有可用的数值评分。")
    check(sum(p["weight"] for p in result["score"] if p["score"] is not None) == result["maxScore"],
          "计分权重与本题满分不一致。")
    answers = {a["sequenceNo"]: a["answerText"] for a in q["answers"]}
    print(f"本题 {result['totalScore']}/{result['maxScore']}，追问 {len(q['followups'])} 次")
    for point in result["score"]:
        if point["score"] is None:
            print(f"  {point['description']}  未评分，不计入满分")
            continue
        check(0 <= point["score"] <= 5, "评分点超出范围。")
        print(f"  {point['description']}  {point['score']}/5")
        if point.get("supplementedAt") or point.get("conceptError") or not point.get("evidence"):
            check(point["score"] <= 4, "补答、初答概念错误或无核实引文的评分点超过 4 分。")
        if point.get("initialScore") is not None:
            print(f"    初答 {point['initialScore']}/5" + ("，概念错误" if point.get("conceptError") else ""))
        sources = point.get("sources") or []
        if point["score"] and not point.get("evidence"):
            check(point.get("evidenceAt") is None and not point.get("supplementedAt"),
                  "无引文的评分点不应标注来源。")
            print("    引文未核实，该点最高 4 分。")
        for source in sources:
            turn, quote = source["turn"], source["quote"]
            check(quote and quote in answers[turn], "引文不属于标注的回答。")
            check(mode == "mock" or len(quote) <= 80, "模型引文超过 80 字。")
            label = "初答" if turn == 0 else f"第 {turn} 次追答"
            print(f"    {label}「{quote}」")
        if point.get("supplementedAt"):
            check(sources and sources[-1]["turn"] == point["supplementedAt"], "补齐序号不一致。")
        if point.get("deepEvidence"):
            check(mode == "mock" or len(point["deepEvidence"]) <= 80, "深挖引文超过 80 字。")
            check(point["deepEvidence"] in answers[1], "深挖引文与追答不符。")
            print(f"    深挖追答「{point['deepEvidence']}」")


def run(api, mode):
    cfg = api.request("config")
    check(cfg["mockEnabled"] == (mode == "mock"), "模式不符，已停止，未创建轮次。")
    if mode == "budget":
        check(not cfg["aiAvailable"] and cfg["aiBreakerOpen"] and cfg["aiBreakerReason"] == "BUDGET_EXHAUSTED",
              "未确认预算熔断，已停止，未提交答案。")
    else:
        check(cfg["aiAvailable"], f"评分暂不可用，原因 {cfg['aiBreakerReason']}。")
    check(not cfg["activeSessionId"], "账号有未完成轮次，请从工作台恢复，本脚本不会放弃已有轮次。")
    check(cfg["remainingSessionsToday"] > 0, "该账号今日已没有剩余轮次。")
    check(cfg["userQuestionsPerSession"] == 5, "当前配置非五题。")
    view = api.request("sessions", {"category": None})
    url = "sessions/" + view["id"]
    print(f"轮次 {view['id']}，本轮共 {view['questionCount']} 题。")
    results = {}
    for i in range(5):
        q = view["currentQuestion"]
        route = url + "/questions/" + q["id"]
        print(f"\n第 {i + 1} 题  {q['originalQuestion']['prompt']}")
        seen_text, seen_targets = set(), set()
        while q["status"] in ("ANSWERING", "FOLLOW_UP"):
            if q["status"] == "FOLLOW_UP":
                f = q["followups"][-1]
                text = re.sub(r"[\W_]+", "", f["prompt"]).casefold()
                check(len(q["followups"]) <= 2 and text not in seen_text
                      and not seen_targets.intersection(f["targetCriteria"]), "发现重复追问或超过次数限制。")
                seen_text.add(text)
                seen_targets.update(f["targetCriteria"])
                print("追问", f["prompt"])
            answer = input("请回答 > ").strip() if mode == "real" else "暂时不知道"
            check(0 < len(answer) <= 2000, "回答长度不符合要求，请从工作台恢复。")
            api.request(route + "/answers", {"answerText": answer, "followupId": q["activeInteractionId"]})
            for _ in range(50):
                q = api.request(url)["currentQuestion"]
                if q["status"] != "PROCESSING":
                    break
                time.sleep(2)
            check(q["status"] in ("FOLLOW_UP", "SCORED", "DEGRADED"), "答题尚未完成，请从工作台恢复。")
        verify_result(q, mode)
        results[q["id"]] = q["result"]
        view = api.request(route + "/next", {})
    report = api.request(url + "/report")
    check(report["scoreStatus"] == ("DEGRADED" if mode == "budget" else "SCORED"), "报告状态异常。")
    check(len(results) == 5 and {q["id"]: q["result"] for q in report["questions"]} == results,
          "报告与答题记录不一致。")
    print(f"五题报告校验通过，状态 {report['scoreStatus']}，总分 {report['totalScore']}。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=["mock", "real", "budget"])
    parser.add_argument("--register", action="store_true", help="首次使用时新建测试账号")
    args = parser.parse_args()
    workspace = Workspace()
    email = input("测试账号邮箱 > ").strip()
    password = getpass.getpass("测试账号密码（不回显）> ")
    workspace.request("auth/register" if args.register else "auth/login", {"email": email, "password": password})
    try:
        run(workspace, args.mode)
    finally:
        workspace.request("auth/logout", {})
