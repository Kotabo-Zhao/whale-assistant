// Only complete, named requests open the setup sheet. Never start a round from chat.
const baicizhan = /^(?:请|麻烦)?(?:小鲸|鲸鱼娘)?(?:你)?(?:帮我|给我|替我)?(?:打开|进入|使用|启动|用|在|去|通过)?百词斩(?:上|里|里面)?[，,。]?(?:帮我|给我|替我)?(?:进行|开始|继续|示范|演示)?(?:自动|自己|自主|连续)?(?:学习|学|背诵|背|复习|练习)(?:(?:一下|今天的|新)?(?:英语|英文)?(?:单词|词汇|词))?[吧啦呀。！!]*$/u

export function studyRequest(text: string): boolean {
  return text.length <= 80 && baicizhan.test(text.replace(/\s+/gu, ''))
}
